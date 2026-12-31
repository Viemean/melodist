/**
 * @file usb-audio-output.c
 * @brief Direct USB audio output via Linux usbdevfs isochronous transfers.
 *
 * Pipeline: pre-allocated ring buffer of USB_AUDIO_NUM_URBS (= 80) URBs.
 * No malloc/free during streaming — completely avoids ARM MTE pointer tag
 * issues on Samsung devices.
 *
 * ISO URBs with ISO_ASAP complete in FIFO order, so we use a simple ring
 * with submit/reap indices. No need to identify which URB was reaped.
 */

#include "usb-audio-output.h"

#include <android/log.h>
#include <errno.h>
#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <math.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

#ifndef USBDEVFS_URB_ISO_ASAP
#define USBDEVFS_URB_ISO_ASAP 0x02
#endif

#define TAG "UsbAudioOutput"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// ── Float → PCM conversion ──────────────────────────────────────────

static inline float clampf(float v) {
  return v > 1.0f ? 1.0f : (v < -1.0f ? -1.0f : v);
}

// Bit-perfect float→int conversion matching FFmpeg's libswresample
// normalization. FFmpeg normalizes: int / 2^N (e.g., int16 / 32768.0).
// Reconversion: float × 2^N gives exact round-trip for 16-bit and 24-bit
// because:
//   - 2^N is exactly representable in float32 (power of 2)
//   - float32 has 24-bit mantissa, covering int16 (16-bit) and int24 (24-bit)
//   exactly
// Clamp after scaling to handle the asymmetry: -1.0 × 32768 = -32768 (valid
// min), but +1.0 × 32768 = 32768 (exceeds max 32767, needs clamping).

static void convertFloatToInt16(const float *src, uint8_t *dst, int n) {
  int16_t *out = (int16_t *)dst;
  for (int i = 0; i < n; i++) {
    float s = clampf(src[i]) * 32768.0f;
    if (s > 32767.0f)
      s = 32767.0f;
    if (s < -32768.0f)
      s = -32768.0f;
    out[i] = (int16_t)s;
  }
}

static void convertFloatToInt24(const float *src, uint8_t *dst, int n) {
  for (int i = 0; i < n; i++) {
    float s = clampf(src[i]) * 8388608.0f;
    if (s > 8388607.0f)
      s = 8388607.0f;
    if (s < -8388608.0f)
      s = -8388608.0f;
    int32_t v = (int32_t)s;
    dst[i * 3] = (uint8_t)(v & 0xFF);
    dst[i * 3 + 1] = (uint8_t)((v >> 8) & 0xFF);
    dst[i * 3 + 2] = (uint8_t)((v >> 16) & 0xFF);
  }
}

static void convertFloatToInt32(const float *src, uint8_t *dst, int n) {
  int32_t *out = (int32_t *)dst;
  for (int i = 0; i < n; i++) {
    // Use double: float32 can't represent 2147483648.0 exactly (needs 31 bits,
    // float32 has 24-bit mantissa). Double has 53-bit mantissa — sufficient.
    double s = (double)clampf(src[i]) * 2147483648.0;
    if (s > 2147483647.0)
      s = 2147483647.0;
    if (s < -2147483648.0)
      s = -2147483648.0;
    out[i] = (int32_t)s;
  }
}

// ── Digital Volume Scaling ──────────────────────────────────────────

static void applyVolumeInt16(int16_t *samples, int count, float gain) {
  for (int i = 0; i < count; i++) {
    samples[i] = (int16_t)(samples[i] * gain);
  }
}

static void applyVolumeInt32(int32_t *samples, int count, float gain) {
  for (int i = 0; i < count; i++) {
    samples[i] = (int32_t)(samples[i] * gain);
  }
}

static void applyVolumeInt24(uint8_t *samples, int count, float gain) {
  for (int i = 0; i < count; i++) {
    int32_t s = (int32_t)((int8_t)samples[i * 3 + 2]) << 16 |
                ((uint32_t)samples[i * 3 + 1]) << 8 |
                ((uint32_t)samples[i * 3]);
    s = (int32_t)(s * gain);
    samples[i * 3] = (uint8_t)(s & 0xFF);
    samples[i * 3 + 1] = (uint8_t)((s >> 8) & 0xFF);
    samples[i * 3 + 2] = (uint8_t)((s >> 16) & 0xFF);
  }
}

// ── Ring buffer management ──────────────────────────────────────────

/**
 * Allocate all URB slots in the ring buffer.
 * Called once at stream creation. All memory stays alive until destroy.
 */
static bool allocRing(UsbAudioContext *ctx) {
  size_t urbStructSize =
      sizeof(struct usbdevfs_urb) +
      USB_AUDIO_PACKETS_PER_URB * sizeof(struct usbdevfs_iso_packet_desc);
  for (int i = 0; i < USB_AUDIO_NUM_URBS; i++) {
    ctx->ring[i].urb = (struct usbdevfs_urb *)calloc(1, urbStructSize);
    ctx->ring[i].buffer = (uint8_t *)malloc(USB_AUDIO_URB_BUFFER_SIZE);
    ctx->ring[i].dataLength = 0;
    if (!ctx->ring[i].urb || !ctx->ring[i].buffer) {
      LOGE("allocRing: OOM at slot %d", i);
      // Free what we allocated
      for (int j = 0; j <= i; j++) {
        free(ctx->ring[j].urb);
        free(ctx->ring[j].buffer);
      }
      return false;
    }
  }
  ctx->ringAllocated = true;
  return true;
}

/**
 * Free all URB slots. Called once at stream destruction.
 */
static void freeRing(UsbAudioContext *ctx) {
  if (!ctx->ringAllocated)
    return;
  for (int i = 0; i < USB_AUDIO_NUM_URBS; i++) {
    free(ctx->ring[i].urb);
    free(ctx->ring[i].buffer);
    ctx->ring[i].urb = NULL;
    ctx->ring[i].buffer = NULL;
  }
  ctx->ringAllocated = false;
}

// ── USB helpers ─────────────────────────────────────────────────────

static double readFeedback(int fd, int ep) {
  size_t urbSz =
      sizeof(struct usbdevfs_urb) + sizeof(struct usbdevfs_iso_packet_desc);
  // Allocate URB + 4-byte feedback buffer together on the heap so the kernel
  // never references stack memory if discard completion is delayed.
  uint8_t *rawMem = (uint8_t *)calloc(1, urbSz + 4);
  if (!rawMem)
    return 0;
  struct usbdevfs_urb *u = (struct usbdevfs_urb *)rawMem;
  uint8_t *fb = rawMem + urbSz;
  u->type = USBDEVFS_URB_TYPE_ISO;
  u->flags = USBDEVFS_URB_ISO_ASAP;
  u->endpoint = (unsigned char)ep;
  u->buffer = fb;
  u->buffer_length = 4;
  u->number_of_packets = 1;
  u->iso_frame_desc[0].length = 4;
  if (ioctl(fd, USBDEVFS_SUBMITURB, u) < 0) {
    free(rawMem);
    return 0;
  }
  struct usbdevfs_urb *c = NULL;
  usleep(2000);
  if (ioctl(fd, USBDEVFS_REAPURBNDELAY, &c) < 0) {
    ioctl(fd, USBDEVFS_DISCARDURB, u);
    bool reaped = false;
    for (int i = 0; i < 200; i++) {
      int ret = ioctl(fd, USBDEVFS_REAPURBNDELAY, &c);
      if (ret == 0 && c == u) {
        reaped = true;
        break;
      }
      if (ret < 0 && errno != EAGAIN) {
        reaped = true; // Device gone (ENODEV/ESHUTDOWN), safe to free
        break;
      }
      usleep(100);
    }
    if (reaped) {
      free(rawMem);
    } else {
      LOGW("readFeedback: timed out waiting for discarded URB completion; "
           "skipping free to avoid kernel UAF");
    }
    return 0;
  }
  double r = 0;
  if (u->iso_frame_desc[0].actual_length >= 4) {
    uint32_t raw = (uint32_t)fb[0] | ((uint32_t)fb[1] << 8) |
                   ((uint32_t)fb[2] << 16) | ((uint32_t)fb[3] << 24);
    r = raw / 65536.0;
  }
  free(rawMem);
  return r;
}

// ── Continuous feedback ─────────────────────────────────────────────

/**
 * Allocate and initialize the feedback URB (called once at creation).
 */
static bool allocFeedbackUrb(UsbAudioContext *ctx) {
  size_t sz =
      sizeof(struct usbdevfs_urb) + sizeof(struct usbdevfs_iso_packet_desc);
  ctx->feedbackUrb = (struct usbdevfs_urb *)calloc(1, sz);
  if (!ctx->feedbackUrb)
    return false;
  ctx->feedbackInFlight = false;
  memset(ctx->feedbackBuffer, 0, sizeof(ctx->feedbackBuffer));
  return true;
}

/**
 * Submit the feedback URB to read the DAC's async feedback endpoint.
 * The endpoint returns 4 bytes (Q16.16 format) reporting the DAC's
 * actual frames-per-microframe.
 */
static bool submitFeedbackUrb(UsbAudioContext *ctx) {
  if (ctx->endpointFeedback <= 0 || !ctx->feedbackUrb || ctx->feedbackInFlight)
    return false;

  struct usbdevfs_urb *u = ctx->feedbackUrb;
  size_t sz =
      sizeof(struct usbdevfs_urb) + sizeof(struct usbdevfs_iso_packet_desc);
  memset(u, 0, sz);
  u->type = USBDEVFS_URB_TYPE_ISO;
  u->flags = USBDEVFS_URB_ISO_ASAP;
  u->endpoint = (unsigned char)ctx->endpointFeedback;
  u->buffer = ctx->feedbackBuffer;
  u->buffer_length = 4;
  u->number_of_packets = 1;
  u->iso_frame_desc[0].length = 4;

  if (ioctl(ctx->fd, USBDEVFS_SUBMITURB, u) < 0) {
    LOGW("submitFeedbackUrb: failed errno=%d (%s)", errno, strerror(errno));
    return false;
  }
  ctx->feedbackInFlight = true;
  return true;
}

/**
 * Process a completed feedback URB: parse the DAC's clock rate and
 * update calibratedFpmf for real-time clock tracking.
 */
#define USB_FEEDBACK_STALL_URB_THRESHOLD 2000

static void handleFeedbackCompletion(UsbAudioContext *ctx) {
  ctx->feedbackInFlight = false;
  ctx->audioUrbsSinceFeedback = 0;

  if (ctx->feedbackDiscarding) {
    ctx->feedbackDiscarding = false;
    ctx->feedbackStalled = false;
    LOGI("Feedback URB recovered after discard; resubmitting");
    submitFeedbackUrb(ctx);
    return;
  }

  ctx->feedbackCount++;
  int urbStatus = ctx->feedbackUrb->status;
  int pktStatus = ctx->feedbackUrb->iso_frame_desc[0].status;
  int actualLen = ctx->feedbackUrb->iso_frame_desc[0].actual_length;

  if (urbStatus == 0 && pktStatus == 0 && actualLen >= 4) {
    uint8_t *fb = ctx->feedbackBuffer;
    uint32_t raw = (uint32_t)fb[0] | ((uint32_t)fb[1] << 8) |
                   ((uint32_t)fb[2] << 16) | ((uint32_t)fb[3] << 24);
    double newFpmf = raw / 65536.0;

    // Sanity check: feedback should be within ±1% of nominal
    double nominal = ctx->sampleRate / 8000.0;
    if (newFpmf > nominal * 0.99 && newFpmf < nominal * 1.01) {
      ctx->calibratedFpmf = newFpmf;
      // Log only every 10000th feedback — logging in the audio path is
      // expensive
      if (ctx->feedbackCount % 10000 == 0) {
        LOGI("Feedback #%lld: fpmf=%.4f (%.1f Hz)",
             (long long)ctx->feedbackCount, newFpmf, newFpmf * 8000.0);
      }
    }
  }

  // Resubmit for continuous tracking
  submitFeedbackUrb(ctx);
}

// ── ISO URB submission / reap ───────────────────────────────────────

/**
 * Submit the URB at ring[submitIdx] with the given packet layout.
 * @param numPackets  Actual number of packets (no zero-length padding)
 * Returns 0 on success, -1 on error.
 */
static int submitRingUrb(UsbAudioContext *ctx, const int *pktSizes,
                         int numPackets, int totalBytes) {
  UrbSlot *slot = &ctx->ring[ctx->submitIdx];
  struct usbdevfs_urb *u = slot->urb;

  // Clear the full URB struct including iso_frame_desc (stale
  // actual_length/status)
  size_t clearSize = sizeof(struct usbdevfs_urb) +
                     numPackets * sizeof(struct usbdevfs_iso_packet_desc);
  memset(u, 0, clearSize);

  u->type = USBDEVFS_URB_TYPE_ISO;
  u->flags = USBDEVFS_URB_ISO_ASAP;
  u->endpoint = (unsigned char)ctx->endpointOut;
  u->buffer = slot->buffer;
  u->buffer_length = totalBytes;
  u->number_of_packets = numPackets;
  for (int i = 0; i < numPackets; i++)
    u->iso_frame_desc[i].length = (unsigned)pktSizes[i];

  slot->dataLength = totalBytes;

  int ret = ioctl(ctx->fd, USBDEVFS_SUBMITURB, u);
  if (ret < 0) {
    LOGE("SUBMITURB FAILED slot=%d ep=0x%02x bytes=%d pkts=%d errno=%d (%s)",
         ctx->submitIdx, ctx->endpointOut, totalBytes, numPackets, errno,
         strerror(errno));
    return -1;
  }

  ctx->submitIdx = (ctx->submitIdx + 1) % USB_AUDIO_NUM_URBS;
  ctx->urbsInFlight++;
  return 0;
}

/**
 * Reap the oldest submitted URB (at ring[reapIdx]).
 * ISO URBs with ISO_ASAP complete in FIFO order, so we always reap
 * the oldest one.
 *
 * IMPORTANT: REAPURBNDELAY returns ANY completed URB — audio or feedback.
 * If we get a feedback URB, we process it (update fpmf, resubmit) and
 * retry. This implements continuous real-time clock calibration on the
 * same thread as audio URB recycling — no second thread, no extra
 * synchronization.
 *
 * @param timeoutMs  Maximum wait in milliseconds
 * @return 0 = success (audio URB reaped), -1 = error, -2 = timeout
 */
static bool isRingAudioUrb(const UsbAudioContext *ctx,
                           const struct usbdevfs_urb *urb) {
  if (!urb)
    return false;
  for (int i = 0; i < USB_AUDIO_NUM_URBS; i++) {
    if (ctx->ring[i].urb == urb) {
      return true;
    }
  }
  return false;
}

static int reapOldestUrb(UsbAudioContext *ctx, int timeoutMs,
                         bool stopWhenNotRunning) {
  struct usbdevfs_urb *c = NULL;

  // Poll with 125µs interval matching USB high-speed microframe timing.
  int iterations = timeoutMs * 8; // 8 iterations per ms (125µs each)
  for (int i = 0; i < iterations; i++) {
    if (stopWhenNotRunning && !atomic_load(&ctx->running)) {
      return -2;
    }
    int ret = ioctl(ctx->fd, USBDEVFS_REAPURBNDELAY, &c);
    if (ret == 0 && c != NULL) {
      // Check if this is a feedback URB (not an audio URB)
      if (c == ctx->feedbackUrb) {
        handleFeedbackCompletion(ctx);
        c = NULL; // retry — we need an audio URB
        continue;
      }
      if (!isRingAudioUrb(ctx, c)) {
        LOGW("reapOldestUrb: ignoring stale non-ring URB %p", c);
        c = NULL;
        continue;
      }
      // Audio URB reaped successfully
      ctx->reapIdx = (ctx->reapIdx + 1) % USB_AUDIO_NUM_URBS;
      ctx->urbsInFlight--;
      if (stopWhenNotRunning && ctx->endpointFeedback > 0 &&
          ctx->feedbackUrb && !ctx->feedbackStalled) {
        ctx->audioUrbsSinceFeedback++;
        if (ctx->audioUrbsSinceFeedback >= USB_FEEDBACK_STALL_URB_THRESHOLD) {
          ctx->audioUrbsSinceFeedback = 0;
          if (!ctx->feedbackInFlight) {
            submitFeedbackUrb(ctx);
          } else if (!ctx->feedbackDiscarding) {
            LOGW("Feedback URB stalled (%d audio URBs); discarding to recover",
                 USB_FEEDBACK_STALL_URB_THRESHOLD);
            ctx->feedbackDiscarding = true;
            ioctl(ctx->fd, USBDEVFS_DISCARDURB, ctx->feedbackUrb);
          } else {
            ctx->feedbackStalled = true;
            LOGW("Feedback endpoint unresponsive after discard; holding "
                 "calibrated fpmf=%.4f",
                 ctx->calibratedFpmf);
          }
        }
      }
      return 0;
    }
    if (ret < 0 && errno != EAGAIN) {
      LOGE("reapOldestUrb: error errno=%d (%s)", errno, strerror(errno));
      return -1;
    }
    usleep(125); // 125µs = 1 USB microframe
  }
  return -2; // timeout
}

/**
 * Drain ALL in-flight URBs. Blocks until every URB is reaped or timeout.
 * @return Number of URBs successfully drained
 */
static int drainAllUrbs(UsbAudioContext *ctx) {
  int drained = 0;
  int initialCount = ctx->urbsInFlight;
  LOGI("drainAllUrbs: draining %d URBs (feedback=%s)...", initialCount,
       ctx->feedbackInFlight ? "in-flight" : "idle");

  // Discard the feedback URB first so it doesn't interfere with draining
  if (ctx->feedbackInFlight && ctx->feedbackUrb) {
    ioctl(ctx->fd, USBDEVFS_DISCARDURB, ctx->feedbackUrb);
    struct usbdevfs_urb *c = NULL;
    bool fbReaped = false;
    for (int i = 0; i < 50; i++) {
      int ret = ioctl(ctx->fd, USBDEVFS_REAPURBNDELAY, &c);
      if (ret == 0 && c != NULL) {
        if (c == ctx->feedbackUrb) {
          fbReaped = true;
          break;
        }
        if (isRingAudioUrb(ctx, c) && ctx->urbsInFlight > 0) {
          ctx->reapIdx = (ctx->reapIdx + 1) % USB_AUDIO_NUM_URBS;
          ctx->urbsInFlight--;
          drained++;
        }
        c = NULL;
        continue;
      }
      if (ret < 0 && errno != EAGAIN) {
        fbReaped = true;
        break;
      }
      usleep(100);
    }
    if (!fbReaped) {
      ctx->feedbackLeaked = true;
      LOGW("drainAllUrbs: feedback URB not reaped in time; deferring free");
    }
    ctx->feedbackInFlight = false;
    ctx->feedbackDiscarding = false;
    ctx->audioUrbsSinceFeedback = 0;
  }

  // Phase 1: try to reap naturally (URBs that completed normally)
  while (ctx->urbsInFlight > 0) {
    int result = reapOldestUrb(ctx, 500, false);
    if (result == 0) {
      drained++;
    } else {
      break;
    }
  }

  if (ctx->urbsInFlight > 0) {
    LOGW("drainAllUrbs: %d/%d reaped naturally, discarding remaining %d",
         drained, initialCount, ctx->urbsInFlight);

    // Phase 2: DISCARD all remaining URBs first
    int toDiscard = ctx->urbsInFlight;
    for (int i = 0; i < toDiscard; i++) {
      int slotIdx = (ctx->reapIdx + i) % USB_AUDIO_NUM_URBS;
      ioctl(ctx->fd, USBDEVFS_DISCARDURB, ctx->ring[slotIdx].urb);
    }

    int reaped = 0;
    bool deviceGone = false;
    for (int attempt = 0; attempt < 500 && reaped < toDiscard; attempt++) {
      struct usbdevfs_urb *c = NULL;
      int ret = ioctl(ctx->fd, USBDEVFS_REAPURBNDELAY, &c);
      if (ret == 0 && c != NULL) {
        if (c == ctx->feedbackUrb) {
          ctx->feedbackLeaked = false;
        } else if (isRingAudioUrb(ctx, c)) {
          reaped++;
        }
      } else if (ret < 0 && errno != EAGAIN) {
        LOGE("drainAllUrbs: reap error errno=%d", errno);
        deviceGone = true;
        break;
      } else {
        usleep(1000); // 1ms
      }
    }
    LOGI("drainAllUrbs: discarded %d, reaped %d completions", toDiscard,
         reaped);
    if (!deviceGone && reaped < toDiscard) {
      ctx->ringLeaked = true;
      LOGW("drainAllUrbs: %d audio URBs still un-reaped; skipping ring free to avoid UAF",
           toDiscard - reaped);
    }
    drained += reaped;

    // Phase 4: Flush any remaining stale completions (from previous
    // sessions' leaked feedback URBs, etc.)
    for (int i = 0; i < 10; i++) {
      struct usbdevfs_urb *c = NULL;
      if (ioctl(ctx->fd, USBDEVFS_REAPURBNDELAY, &c) == 0 && c != NULL) {
        LOGW("drainAllUrbs: flushed stale completion %p", c);
        drained++;
      } else {
        break;
      }
    }
  }

  // Reset ring to clean state
  ctx->urbsInFlight = 0;
  ctx->submitIdx = 0;
  ctx->reapIdx = 0;

  LOGI("drainAllUrbs: drained %d/%d, ring reset", drained, initialCount);
  return drained;
}

// ── Integer padding (lossless, zero float) ──────────────────────────

// 16-bit → 32-bit: shift left 16
void padInt16ToInt32(const uint8_t *src, uint8_t *dst, int numSamples) {
  int32_t *out = (int32_t *)dst;
  const int16_t *in16 = (const int16_t *)src;
  for (int i = 0; i < numSamples; i++)
    out[i] = (int32_t)((uint32_t)(int32_t)in16[i] << 16);
}

// int32 (24-bit sign-extended from libFLAC) → 32-bit: shift left 8
void shiftInt32From24(const uint8_t *src, uint8_t *dst, int numSamples) {
  int32_t *out = (int32_t *)dst;
  const int32_t *in32 = (const int32_t *)src;
  for (int i = 0; i < numSamples; i++)
    out[i] = (int32_t)((uint32_t)in32[i] << 8);
}

// 24-bit packed (3 bytes/sample) → 32-bit: read 3 bytes, sign-extend, shift
// left 8
void padInt24ToInt32(const uint8_t *src, uint8_t *dst, int numSamples) {
  int32_t *out = (int32_t *)dst;
  for (int i = 0; i < numSamples; i++) {
    uint32_t s = (uint32_t)src[i * 3] | ((uint32_t)src[i * 3 + 1] << 8) |
                 ((uint32_t)src[i * 3 + 2] << 16);
    if (s & 0x800000U)
      s |= 0xFF000000U; // sign-extend from 24 to 32 bits
    out[i] = (int32_t)(s << 8); // shift to fill 32-bit range
  }
}

// 16-bit → 24-bit packed (3 bytes/sample): zero-pad LSB
static void padInt16ToInt24(const uint8_t *src, uint8_t *dst, int numSamples) {
  for (int i = 0; i < numSamples; i++) {
    dst[i * 3] = 0;
    dst[i * 3 + 1] = src[i * 2];
    dst[i * 3 + 2] = src[i * 2 + 1];
  }
}

// 24-bit packed → 16-bit: take top 2 bytes
static void truncateInt24ToInt16(const uint8_t *src, uint8_t *dst,
                                 int numSamples) {
  for (int i = 0; i < numSamples; i++) {
    dst[i * 2] = src[i * 3 + 1];
    dst[i * 2 + 1] = src[i * 3 + 2];
  }
}

// 32-bit → 24-bit packed: take top 3 bytes
static void truncateInt32ToInt24(const uint8_t *src, uint8_t *dst,
                                 int numSamples) {
  for (int i = 0; i < numSamples; i++) {
    dst[i * 3] = src[i * 4 + 1];
    dst[i * 3 + 1] = src[i * 4 + 2];
    dst[i * 3 + 2] = src[i * 4 + 3];
  }
}

// 32-bit → 16-bit: take top 2 bytes
static void truncateInt32ToInt16(const uint8_t *src, uint8_t *dst,
                                 int numSamples) {
  for (int i = 0; i < numSamples; i++) {
    dst[i * 2] = src[i * 4 + 2];
    dst[i * 2 + 1] = src[i * 4 + 3];
  }
}

// ── Shared URB submission logic ─────────────────────────────────────

/**
 * Submit PCM data (already in the target bit depth) to the USB pipeline.
 * Used by both nativeUsbAudioWrite (float path) and nativeUsbAudioWriteRaw.
 */
void submitPcmToUrbs(UsbAudioContext *ctx, const uint8_t *pcmData,
                     int totalBytes) {
  // Prepend any residual bytes from the previous call to avoid
  // micro-discontinuities (pops) at buffer boundaries.
  const uint8_t *data = pcmData;
  int dataLen = totalBytes;
  uint8_t *mergedBuf = NULL;

  if (ctx->residualBytes > 0 && totalBytes > 0) {
    dataLen = ctx->residualBytes + totalBytes;
    mergedBuf = (uint8_t *)malloc(dataLen);
    if (!mergedBuf) {
      LOGE("submitPcmToUrbs: OOM merging %d residual + %d bytes",
           ctx->residualBytes, totalBytes);
      return;
    }
    memcpy(mergedBuf, ctx->residualBuffer, ctx->residualBytes);
    memcpy(mergedBuf + ctx->residualBytes, pcmData, totalBytes);
    data = mergedBuf;
    ctx->residualBytes = 0;
  }

  int offset = 0;
  // Use calibrated fpmf from DAC's async feedback endpoint (read at start).
  // This matches the DAC's actual hardware clock instead of the nominal rate.
  double fpmf = ctx->calibratedFpmf;

  while (offset < dataLen && atomic_load(&ctx->running)) {
    int pktSizes[USB_AUDIO_PACKETS_PER_URB];
    int numPackets = 0;
    int urbBytes = 0;

    double localAcc = ctx->frameAccumulator;
    for (int p = 0; p < USB_AUDIO_PACKETS_PER_URB; p++) {
      int remaining = dataLen - offset - urbBytes;
      if (remaining <= 0)
        break;

      localAcc += fpmf;
      int frames = (int)localAcc;
      int b = frames * ctx->bytesPerFrame;

      if (b > remaining) {
        // Not enough data for a full packet — don't truncate.
        // Save remaining data for next call to avoid short ISO packets
        // that create silence microframes in the xHCI schedule.
        break;
      }

      localAcc -= frames;
      pktSizes[p] = b;
      urbBytes += b;
      numPackets++;
    }

    // Never submit short URBs (< full packet count). Short URBs create
    // empty ISO microframes in the xHCI schedule — the DAC receives
    // silence for those microframes → audible click/pop.
    // Instead, save leftover data for the next write() call.
    if (numPackets < USB_AUDIO_PACKETS_PER_URB) {
      int leftover = dataLen - offset;
      if (leftover > 0 && leftover <= (int)sizeof(ctx->residualBuffer)) {
        memcpy(ctx->residualBuffer, data + offset, leftover);
        ctx->residualBytes = leftover;
      } else if (leftover > (int)sizeof(ctx->residualBuffer)) {
        LOGW("submitPcmToUrbs: leftover %d exceeds residualBuffer %zu", leftover,
             sizeof(ctx->residualBuffer));
      }
      break;
    }

    ctx->frameAccumulator = localAcc;

    if (ctx->urbsInFlight >= USB_AUDIO_NUM_URBS) {
      int result = reapOldestUrb(ctx, 200, true);
      if (result == -2) {
        LOGE("submitPcmToUrbs: reap timeout, inflight=%d", ctx->urbsInFlight);
        drainAllUrbs(ctx);
        atomic_store(&ctx->running, false);
        free(mergedBuf);
        return;
      } else if (result < 0) {
        atomic_store(&ctx->running, false);
        free(mergedBuf);
        return;
      }
    }

    if (urbBytes <= 0 || urbBytes > USB_AUDIO_URB_BUFFER_SIZE) {
      LOGE("submitPcmToUrbs: urbBytes %d exceeds USB_AUDIO_URB_BUFFER_SIZE %d "
           "(rate=%d ch=%d bits=%d), stopping stream",
           urbBytes, USB_AUDIO_URB_BUFFER_SIZE, ctx->sampleRate,
           ctx->channelCount, ctx->bitDepth);
      atomic_store(&ctx->running, false);
      free(mergedBuf);
      return;
    }

    UrbSlot *slot = &ctx->ring[ctx->submitIdx];
    memcpy(slot->buffer, data + offset, urbBytes);

    if (submitRingUrb(ctx, pktSizes, numPackets, urbBytes) < 0) {
      LOGE("submitPcmToUrbs: submit failed, stopping stream");
      atomic_store(&ctx->running, false);
      free(mergedBuf);
      return;
    }
    offset += urbBytes;
  }

  // Save any leftover bytes for the next call.
  // This catches sub-frame leftovers (the short-URB case is handled above).
  int leftover = dataLen - offset;
  if (leftover > 0 && leftover <= (int)sizeof(ctx->residualBuffer) &&
      ctx->residualBytes == 0) {
    memcpy(ctx->residualBuffer, data + offset, leftover);
    ctx->residualBytes = leftover;
  } else if (leftover > (int)sizeof(ctx->residualBuffer) &&
             ctx->residualBytes == 0) {
    LOGW("submitPcmToUrbs: trailing leftover %d exceeds residualBuffer %zu",
         leftover, sizeof(ctx->residualBuffer));
  }

  free(mergedBuf);
}

// ── JNI entry points ────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbAudioCreate(
    JNIEnv *env, jobject thiz, jint fd, jint ifId, jint epOut, jint epFb,
    jint rate, jint ch, jint bits, jint maxPkt) {
  (void)env;
  (void)thiz;
  LOGI("Create: fd=%d ep=0x%02x rate=%d ch=%d bits=%d maxPkt=%d", fd, epOut,
       rate, ch, bits, maxPkt);
  UsbAudioContext *ctx = (UsbAudioContext *)calloc(1, sizeof(UsbAudioContext));
  if (!ctx)
    return 0;
  ctx->fd = fd;
  ctx->interfaceId = ifId;
  ctx->endpointOut = epOut;
  ctx->endpointFeedback = epFb;
  ctx->sampleRate = rate;
  ctx->channelCount = ch;
  ctx->bitDepth = bits;
  ctx->bytesPerSample = bits / 8;
  ctx->bytesPerFrame = (bits / 8) * ch;
  ctx->maxPacketSize = maxPkt;
  atomic_store(&ctx->running, false);
  ctx->transferBuffer = NULL;
  ctx->transferBufferCapacity = 0;
  atomic_store(&ctx->framesWritten, 0);
  atomic_store(&ctx->volume, 1.0f);
  ctx->interfaceClaimed = true;
  ctx->submitIdx = 0;
  ctx->reapIdx = 0;
  ctx->urbsInFlight = 0;
  ctx->ringAllocated = false;
  ctx->frameAccumulator = 0.0;
  ctx->calibratedFpmf = rate / 8000.0;
  ctx->residualBytes = 0;
  memset(ctx->residualBuffer, 0, sizeof(ctx->residualBuffer));
  memset(ctx->ring, 0, sizeof(ctx->ring));
  ctx->feedbackUrb = NULL;
  ctx->feedbackInFlight = false;
  ctx->feedbackDiscarding = false;
  ctx->feedbackStalled = false;
  ctx->audioUrbsSinceFeedback = 0;
  ctx->feedbackCount = 0;
  memset(ctx->feedbackBuffer, 0, sizeof(ctx->feedbackBuffer));

  if (!allocRing(ctx)) {
    free(ctx);
    return 0;
  }

  if (!allocFeedbackUrb(ctx)) {
    freeRing(ctx);
    free(ctx);
    return 0;
  }

  return (jlong)(uintptr_t)ctx;
}

JNIEXPORT jboolean JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbAudioSetAltSetting(
    JNIEnv *env, jobject thiz, jlong h, jint alt) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return JNI_FALSE;
  struct usbdevfs_setinterface si = {0};
  si.interface = (unsigned)ctx->interfaceId;
  si.altsetting = (unsigned)alt;
  int r = ioctl(ctx->fd, USBDEVFS_SETINTERFACE, &si);
  LOGI("setAlt(%d,%d): ret=%d errno=%d", ctx->interfaceId, alt, r, errno);
  return r >= 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbAudioSetSampleRate(
    JNIEnv *env, jobject thiz, jlong h, jint rate, jint csId) {
  (void)env;
  (void)thiz;
  (void)csId;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return JNI_FALSE;
  ctx->sampleRate = rate;
  return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbAudioStart(JNIEnv *env,
                                                                  jobject thiz,
                                                                  jlong h) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return JNI_FALSE;
  atomic_store(&ctx->running, true);
  atomic_store(&ctx->framesWritten, 0);
  ctx->submitIdx = 0;
  ctx->reapIdx = 0;
  ctx->urbsInFlight = 0;
  ctx->frameAccumulator = 0.0;
  ctx->residualBytes = 0;
  ctx->feedbackDiscarding = false;
  ctx->feedbackStalled = false;
  ctx->audioUrbsSinceFeedback = 0;
  ctx->feedbackCount = 0;

  // Initial calibration from the DAC's async feedback endpoint.
  // Pipeline is empty here, so REAPURBNDELAY can only return the feedback URB.
  double nominalFpmf = ctx->sampleRate / 8000.0;
  ctx->calibratedFpmf = nominalFpmf;

  if (ctx->endpointFeedback > 0) {
    double fb = readFeedback(ctx->fd, ctx->endpointFeedback);
    // Sanity check: accept initial feedback only if within ±10% of nominal.
    // If DAC clock has not locked yet (e.g. still at default 384kHz while
    // target is 44.1kHz), fallback to nominalFpmf to prevent overspeed buffer
    // underrun.
    if (fb > nominalFpmf * 0.90 && fb < nominalFpmf * 1.10) {
      ctx->calibratedFpmf = fb;
      LOGI(
          "Start: initial feedback=%.4f fpmf (%.1f Hz), nominal=%.4f (%.1f Hz)",
          fb, fb * 8000.0, nominalFpmf, nominalFpmf * 8000.0);
    } else {
      LOGW("Start: initial feedback %.4f out of bounds for nominal %.4f (%.1f "
           "Hz), using nominal",
           fb, nominalFpmf, nominalFpmf * 8000.0);
      ctx->calibratedFpmf = nominalFpmf;
    }

    // Start continuous feedback: submit a feedback URB that will be
    // automatically recycled in the reap loop during streaming.
    // The host controller schedules the feedback endpoint once per
    // microframe (~1 ms effective interval).
    submitFeedbackUrb(ctx);
  }

  LOGI("Start: rate=%d ch=%d bits=%d ring=%d slots×%dpkt fpmf=%.4f feedback=%s",
       ctx->sampleRate, ctx->channelCount, ctx->bitDepth, USB_AUDIO_NUM_URBS,
       USB_AUDIO_PACKETS_PER_URB, ctx->calibratedFpmf,
       ctx->feedbackInFlight ? "continuous" : "one-shot");
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbAudioWrite(
    JNIEnv *env, jobject thiz, jlong h, jfloatArray pcm) {
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx || !atomic_load(&ctx->running))
    return;

  jint totalSamples = (*env)->GetArrayLength(env, pcm);
  if (totalSamples <= 0)
    return;
  int totalFrames = totalSamples / ctx->channelCount;
  int totalBytes = totalSamples * ctx->bytesPerSample;

  // Resize transfer buffer if needed
  if (!ctx->transferBuffer || ctx->transferBufferCapacity < totalBytes) {
    free(ctx->transferBuffer);
    uint8_t *newBuf = (uint8_t *)malloc(totalBytes);
    if (!newBuf) {
      ctx->transferBuffer = NULL;
      ctx->transferBufferCapacity = 0;
      LOGE("nativeUsbAudioWrite: OOM allocating transferBuffer (%d bytes)",
           totalBytes);
      return;
    }
    ctx->transferBuffer = newBuf;
    ctx->transferBufferCapacity = totalBytes;
  }

  struct timespec writeStart, writeEnd;
  clock_gettime(CLOCK_MONOTONIC, &writeStart);
  static long writeCallCount = 0;
  writeCallCount++;

  // Convert float PCM to target bit depth
  jfloat *f = (*env)->GetFloatArrayElements(env, pcm, NULL);
  if (!f)
    return;
  switch (ctx->bitDepth) {
  case 16:
    convertFloatToInt16(f, ctx->transferBuffer, totalSamples);
    break;
  case 24:
    convertFloatToInt24(f, ctx->transferBuffer, totalSamples);
    break;
  case 32:
    convertFloatToInt32(f, ctx->transferBuffer, totalSamples);
    break;
  default:
    (*env)->ReleaseFloatArrayElements(env, pcm, f, JNI_ABORT);
    return;
  }
  (*env)->ReleaseFloatArrayElements(env, pcm, f, JNI_ABORT);

  float currentVolume = atomic_load(&ctx->volume);
  if (currentVolume < 0.999f) {
    float gain = currentVolume * currentVolume;
    if (ctx->bitDepth == 16) {
      applyVolumeInt16((int16_t *)ctx->transferBuffer, totalSamples, gain);
    } else if (ctx->bitDepth == 32) {
      applyVolumeInt32((int32_t *)ctx->transferBuffer, totalSamples, gain);
    } else if (ctx->bitDepth == 24) {
      applyVolumeInt24(ctx->transferBuffer, totalSamples, gain);
    }
  }

  // Submit converted PCM to USB pipeline (shared with raw path)
  submitPcmToUrbs(ctx, ctx->transferBuffer, totalBytes);

  int64_t written =
      atomic_fetch_add(&ctx->framesWritten, totalFrames) + totalFrames;

  clock_gettime(CLOCK_MONOTONIC, &writeEnd);
  long writeUs = (writeEnd.tv_sec - writeStart.tv_sec) * 1000000L +
                 (writeEnd.tv_nsec - writeStart.tv_nsec) / 1000L;
  // Log every call that took > 10ms, or every 100th call
  if (writeUs > 10000 || writeCallCount % 100 == 0) {
    LOGI("nativeWrite #%ld: %d samples, %ldus (%.1fms), inflight=%d",
         writeCallCount, totalSamples, writeUs, writeUs / 1000.0,
         ctx->urbsInFlight);
  }

  // Periodic logging (~once per second)
  if (ctx->sampleRate > 0 && written % ctx->sampleRate < (int64_t)totalFrames) {
    LOGI("Write: %lld frames (~%.0f sec) inflight=%d fpmf=%.4f (%.1f Hz)",
         (long long)written, (double)written / ctx->sampleRate,
         ctx->urbsInFlight, ctx->calibratedFpmf, ctx->calibratedFpmf * 8000.0);
  }
}

JNIEXPORT void JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbAudioStop(JNIEnv *env,
                                                                 jobject thiz,
                                                                 jlong h) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return;
  atomic_store(&ctx->running, false);
  LOGI("Stop: %lld frames, %d URBs in flight",
       (long long)atomic_load(&ctx->framesWritten), ctx->urbsInFlight);
}

JNIEXPORT void JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeFlush(JNIEnv *env,
                                                          jobject thiz,
                                                          jlong h) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return;
  ctx->frameAccumulator = 0.0;
  ctx->residualBytes = 0;
  atomic_store(&ctx->framesWritten, 0);
  LOGI("Flush: frameAccumulator, residual, and framesWritten reset");
}

JNIEXPORT jint JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeDrainUrbs(JNIEnv *env,
                                                              jobject thiz,
                                                              jlong h) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return 0;
  atomic_store(&ctx->running, false);
  return drainAllUrbs(ctx);
}

JNIEXPORT void JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbAudioDestroy(
    JNIEnv *env, jobject thiz, jlong h) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return;
  atomic_store(&ctx->running, false);

  if (ctx->urbsInFlight > 0 || ctx->feedbackInFlight) {
    drainAllUrbs(ctx);
  }

  if (!ctx->ringLeaked) {
    freeRing(ctx);
  }
  if (!ctx->feedbackLeaked) {
    free(ctx->feedbackUrb);
    ctx->feedbackUrb = NULL;
  }
  free(ctx->transferBuffer);
  LOGI("Destroy: %lld frames total (ringLeaked=%d, fbLeaked=%d)",
       (long long)atomic_load(&ctx->framesWritten),
       ctx->ringLeaked ? 1 : 0,
       ctx->feedbackLeaked ? 1 : 0);
  if (!ctx->feedbackLeaked) {
    free(ctx);
  }
}

JNIEXPORT jboolean JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeIsRunning(JNIEnv *env,
                                                              jobject thiz,
                                                              jlong h) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return JNI_FALSE;
  return atomic_load(&ctx->running) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeGetFramesWritten(
    JNIEnv *env, jobject thiz, jlong h) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return 0;
  return (jlong)atomic_load(&ctx->framesWritten);
}

JNIEXPORT void JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeSetVolume(
    JNIEnv *env, jobject thiz, jlong h, jfloat volume) {
  (void)env;
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx)
    return;
  if (volume < 0.0f)
    volume = 0.0f;
  if (volume > 1.0f)
    volume = 1.0f;
  atomic_store(&ctx->volume, volume);
}

JNIEXPORT jint JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbReset(JNIEnv *env,
                                                             jclass clazz,
                                                             jint fd) {
  (void)env;
  (void)clazz;
  LOGI("USBDEVFS_RESET fd=%d", fd);
  int ret = ioctl(fd, USBDEVFS_RESET, 0);
  if (ret < 0) {
    LOGE("RESET FAILED errno=%d", errno);
    return ret;
  }
  LOGI("RESET OK, claiming interfaces...");
  struct usbdevfs_ioctl cmd = {0};
  cmd.ifno = 0;
  cmd.ioctl_code = USBDEVFS_DISCONNECT;
  ioctl(fd, USBDEVFS_IOCTL, &cmd);
  int i0 = 0;
  ioctl(fd, USBDEVFS_CLAIMINTERFACE, &i0);
  cmd.ifno = 1;
  ioctl(fd, USBDEVFS_IOCTL, &cmd);
  int i1 = 1;
  ioctl(fd, USBDEVFS_CLAIMINTERFACE, &i1);
  struct usbdevfs_setinterface si = {0};
  si.interface = 1;
  si.altsetting = 0;
  ioctl(fd, USBDEVFS_SETINTERFACE, &si);
  return 0;
}

// ── Raw bytes write (no float, for libFLAC integer path) ────────────

JNIEXPORT void JNICALL
Java_org_melodist_playback_usb_UsbAudioStream_nativeUsbAudioWriteRaw(
    JNIEnv *env, jobject thiz, jlong h, jbyteArray pcm, jint inputBitDepth) {
  (void)thiz;
  UsbAudioContext *ctx = (UsbAudioContext *)(uintptr_t)h;
  if (!ctx || !atomic_load(&ctx->running))
    return;

  jint inputBytes = (*env)->GetArrayLength(env, pcm);
  if (inputBytes <= 0)
    return;

  int inputBps = inputBitDepth / 8;
  if (inputBps <= 0) {
    LOGE("WriteRaw: invalid inputBitDepth=%d", inputBitDepth);
    return;
  }
  int totalSamples = inputBytes / inputBps;
  if (totalSamples <= 0 || ctx->channelCount <= 0 || ctx->bytesPerSample <= 0) {
    return;
  }
  int totalFrames = totalSamples / ctx->channelCount;
  int outputBytes = totalSamples * ctx->bytesPerSample;

  // Resize transfer buffer if needed
  if (!ctx->transferBuffer || ctx->transferBufferCapacity < outputBytes) {
    free(ctx->transferBuffer);
    uint8_t *newBuf = (uint8_t *)malloc(outputBytes);
    if (!newBuf) {
      ctx->transferBuffer = NULL;
      ctx->transferBufferCapacity = 0;
      LOGE("nativeUsbAudioWriteRaw: OOM allocating transferBuffer (%d bytes)",
           outputBytes);
      return;
    }
    ctx->transferBuffer = newBuf;
    ctx->transferBufferCapacity = outputBytes;
  }

  jbyte *rawData = (*env)->GetByteArrayElements(env, pcm, NULL);
  if (!rawData)
    return;

  // Bit-depth matching: convert input to DAC's bit depth (integer ops only)
  if (inputBitDepth == ctx->bitDepth) {
    // Copy exact aligned outputBytes (<= inputBytes) to prevent buffer overflow
    memcpy(ctx->transferBuffer, rawData, outputBytes);
  } else if (inputBitDepth == 16 && ctx->bitDepth == 32) {
    padInt16ToInt32((uint8_t *)rawData, ctx->transferBuffer, totalSamples);
  } else if (inputBitDepth == 16 && ctx->bitDepth == 24) {
    padInt16ToInt24((uint8_t *)rawData, ctx->transferBuffer, totalSamples);
  } else if (inputBitDepth == 24 && ctx->bitDepth == 32) {
    // 24-bit packed (3 bytes/sample) → 32-bit: sign-extend + shift left 8
    padInt24ToInt32((uint8_t *)rawData, ctx->transferBuffer, totalSamples);
  } else if (inputBitDepth == 24 && ctx->bitDepth == 16) {
    truncateInt24ToInt16((uint8_t *)rawData, ctx->transferBuffer, totalSamples);
  } else if (inputBitDepth == 32 && ctx->bitDepth == 24) {
    truncateInt32ToInt24((uint8_t *)rawData, ctx->transferBuffer, totalSamples);
  } else if (inputBitDepth == 32 && ctx->bitDepth == 16) {
    truncateInt32ToInt16((uint8_t *)rawData, ctx->transferBuffer, totalSamples);
  } else {
    LOGE("WriteRaw: unsupported bit-depth conversion %d → %d", inputBitDepth,
         ctx->bitDepth);
    (*env)->ReleaseByteArrayElements(env, pcm, rawData, JNI_ABORT);
    return;
  }

  (*env)->ReleaseByteArrayElements(env, pcm, rawData, JNI_ABORT);

  float currentVolume = atomic_load(&ctx->volume);
  if (currentVolume < 0.999f) {
    float gain = currentVolume * currentVolume;
    if (ctx->bitDepth == 16) {
      applyVolumeInt16((int16_t *)ctx->transferBuffer, totalSamples, gain);
    } else if (ctx->bitDepth == 32) {
      applyVolumeInt32((int32_t *)ctx->transferBuffer, totalSamples, gain);
    } else if (ctx->bitDepth == 24) {
      applyVolumeInt24(ctx->transferBuffer, totalSamples, gain);
    }
  }

  // Submit to USB pipeline
  submitPcmToUrbs(ctx, ctx->transferBuffer, outputBytes);

  int64_t written =
      atomic_fetch_add(&ctx->framesWritten, totalFrames) + totalFrames;
  if (ctx->sampleRate > 0 && written % ctx->sampleRate < (int64_t)totalFrames) {
    LOGI("WriteRaw: %lld frames (~%.0f sec) inflight=%d inputBits=%d fpmf=%.4f "
         "fb#%lld",
         (long long)written, (double)written / ctx->sampleRate,
         ctx->urbsInFlight, inputBitDepth, ctx->calibratedFpmf,
         (long long)ctx->feedbackCount);
  }
}

JNIEXPORT void JNICALL
Java_org_melodist_playback_usb_UsbAudioDevice_nativeReleaseAndResetDevice(
    JNIEnv *env, jobject thiz, jint fd, jint controlIfno, jint streamingIfno) {
  (void)env;
  (void)thiz;
  if (fd < 0) {
    return;
  }

  // Reset streaming interface to altsetting 0 (zero bandwidth)
  if (streamingIfno >= 0) {
    struct usbdevfs_setinterface si = {0};
    si.interface = (unsigned int)streamingIfno;
    si.altsetting = 0;
    ioctl(fd, USBDEVFS_SETINTERFACE, &si);
  }

  // Release claimed interfaces
  if (streamingIfno >= 0) {
    unsigned int ifno = (unsigned int)streamingIfno;
    ioctl(fd, USBDEVFS_RELEASEINTERFACE, &ifno);
  }
  if (controlIfno >= 0) {
    unsigned int ifno = (unsigned int)controlIfno;
    ioctl(fd, USBDEVFS_RELEASEINTERFACE, &ifno);
  }

  // Re-attach kernel drivers via USBDEVFS_CONNECT
  struct usbdevfs_ioctl cmd = {0};
  if (controlIfno >= 0) {
    cmd.ifno = controlIfno;
    cmd.ioctl_code = USBDEVFS_CONNECT;
    ioctl(fd, USBDEVFS_IOCTL, &cmd);
  }
  if (streamingIfno >= 0) {
    cmd.ifno = streamingIfno;
    cmd.ioctl_code = USBDEVFS_CONNECT;
    ioctl(fd, USBDEVFS_IOCTL, &cmd);
  }

  // Trigger USB port reset so kernel re-enumerates the audio card
  LOGI("nativeReleaseAndResetDevice: triggering USBDEVFS_RESET on fd=%d", fd);
  ioctl(fd, USBDEVFS_RESET, 0);
}
