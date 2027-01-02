package org.melodist.mobile.ui.settings.sections

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.api.EditableUserProfile
import org.melodist.api.MusicApiService
import org.melodist.api.USER_GENDER_FEMALE
import org.melodist.api.USER_GENDER_MALE
import org.melodist.api.USER_GENDER_UNKNOWN
import org.melodist.api.USER_NICKNAME_MAX_LENGTH
import org.melodist.api.UserProfile
import org.melodist.api.UserSession
import org.melodist.api.alterUserAvatar
import org.melodist.api.alterUserBirthday
import org.melodist.api.alterUserGender
import org.melodist.api.alterUserNickname
import org.melodist.api.fetchEditableUserProfile
import org.melodist.api.uploadUserAvatar
import org.melodist.api.validateUserNickname
import org.melodist.data.UserSessionManager
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.melodist.core.ui.R as CoreUiR

private const val MAX_AVATAR_BYTES = 3_000_000
private const val MAX_AVATAR_DECODE_SIDE = 2048
private const val MAX_AVATAR_OUTPUT_SIDE = 1080
private const val MAX_AVATAR_CROP_ZOOM = 5f

/**
 * 个人资料编辑底部抽屉，支持修改头像、昵称、性别与生日。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditUserProfileSheet(
    userProfile: UserProfile,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    val apiService = remember { MusicApiService.shared }

    var isLoading by remember { mutableStateOf(true) }
    var isUploadingAvatar by remember { mutableStateOf(false) }
    var isSavingNick by remember { mutableStateOf(false) }
    var isSavingGender by remember { mutableStateOf(false) }
    var isSavingBirthday by remember { mutableStateOf(false) }

    var serverNick by remember { mutableStateOf(userProfile.nick) }
    var nickInput by remember { mutableStateOf(userProfile.nick) }
    var avatarUrl by remember { mutableStateOf(userProfile.effectiveAvatarUrl) }
    var auditingAvatarUrl by remember { mutableStateOf("") }
    var hasAuditingAvatar by remember { mutableStateOf(false) }
    var gender by remember { mutableIntStateOf(USER_GENDER_UNKNOWN) }
    var birthday by remember { mutableIntStateOf(0) }
    var canAlterBirthday by remember { mutableStateOf(true) }
    var birthdayHint by remember { mutableStateOf("") }
    var isCertified by remember { mutableStateOf(false) }
    var certifiedHintMsg by remember { mutableStateOf("") }

    var pendingCropBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var showBirthdayPicker by remember { mutableStateOf(false) }
    var pendingBirthday by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        isLoading = true
        val fetched: EditableUserProfile? = apiService.fetchEditableUserProfile()
        if (fetched != null) {
            if (fetched.nick.isNotBlank()) {
                serverNick = fetched.nick
                nickInput = fetched.nick
            }
            if (fetched.avatarUrl.isNotBlank()) {
                avatarUrl =
                    if (fetched.avatarUrl.contains("t_user_default") && userProfile.effectiveAvatarUrl.isNotBlank()) {
                        userProfile.effectiveAvatarUrl
                    } else {
                        fetched.avatarUrl
                    }
            }
            auditingAvatarUrl = fetched.auditingAvatarUrl
            hasAuditingAvatar = fetched.hasAuditingAvatar
            gender = fetched.gender
            birthday = fetched.birthday
            canAlterBirthday = fetched.canAlterBirthday
            birthdayHint = fetched.birthdayHint
            isCertified = fetched.isCertified
            certifiedHintMsg = fetched.certifiedHintMsg
        }
        isLoading = false
    }

    suspend fun uploadAvatarBytes(jpegBytes: ByteArray) {
        val uploadRes = apiService.uploadUserAvatar(jpegBytes)
        if (!uploadRes.success) {
            Toast
                .makeText(
                    context,
                    uploadRes.message.ifBlank { "头像上传失败" },
                    Toast.LENGTH_SHORT,
                ).show()
            return
        }
        val alterRes = apiService.alterUserAvatar(uploadRes.url)
        when {
            alterRes.isSuccess -> {
                avatarUrl = uploadRes.url
                hasAuditingAvatar = false
                auditingAvatarUrl = ""
                UserSessionManager.save(context)
                Toast.makeText(context, "头像已更新", Toast.LENGTH_SHORT).show()
            }

            alterRes.isAuditing -> {
                hasAuditingAvatar = true
                auditingAvatarUrl = uploadRes.url
                Toast
                    .makeText(
                        context,
                        alterRes.message.ifBlank { "头像已提交审核" },
                        Toast.LENGTH_SHORT,
                    ).show()
            }

            alterRes.isCertifiedRestricted -> {
                isCertified = true
                if (alterRes.message.isNotBlank()) {
                    certifiedHintMsg = alterRes.message
                }
                Toast
                    .makeText(
                        context,
                        alterRes.message.ifBlank { "认证用户暂不支持直接修改头像" },
                        Toast.LENGTH_SHORT,
                    ).show()
            }

            else -> {
                Toast
                    .makeText(
                        context,
                        alterRes.message.ifBlank { "头像保存失败" },
                        Toast.LENGTH_SHORT,
                    ).show()
            }
        }
    }

    val avatarPickerLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val bitmap = decodeOrientedAvatarBitmap(context, uri)
                if (bitmap == null) {
                    Toast.makeText(context, "图片读取失败", Toast.LENGTH_SHORT).show()
                } else {
                    pendingCropBitmap = bitmap
                }
            }
        }

    val nickValidation = remember(nickInput) { validateUserNickname(nickInput) }
    val displayAvatarUrl = auditingAvatarUrl.ifBlank { avatarUrl }
    val qqNumber = remember(userProfile) { resolveQqNumberForAvatar(userProfile) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp),
        ) {
            Text(
                text = "编辑个人资料",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            if (isLoading) {
                Spacer(modifier = Modifier.height(12.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (isCertified) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = certifiedHintMsg.ifBlank { "认证账号暂不支持直接修改头像和昵称" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(84.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !isUploadingAvatar && !isCertified) {
                                avatarPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                    contentAlignment = Alignment.Center,
                ) {
                    if (displayAvatarUrl.isNotBlank()) {
                        AsyncImage(
                            model = displayAvatarUrl,
                            contentDescription = "用户头像",
                            modifier = Modifier.size(84.dp).clip(CircleShape),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Box(
                            modifier =
                                Modifier
                                    .size(84.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_account_circle),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(52.dp),
                            )
                        }
                    }

                    if (isUploadingAvatar) {
                        Box(
                            modifier =
                                Modifier
                                    .size(84.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.4f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(26.dp),
                                strokeWidth = 2.5.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    } else if (!isCertified) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier =
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(28.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_edit),
                                    contentDescription = "更换头像",
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }

                if (hasAuditingAvatar) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            text = "头像审核中",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }

                if (!isCertified && qqNumber != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    TextButton(
                        enabled = !isUploadingAvatar,
                        onClick = {
                            scope.launch {
                                isUploadingAvatar = true
                                try {
                                    val bytes = downloadQqAvatarJpeg(qqNumber)
                                    if (bytes == null) {
                                        Toast.makeText(context, "获取 QQ 头像失败", Toast.LENGTH_SHORT).show()
                                    } else {
                                        uploadAvatarBytes(bytes)
                                    }
                                } finally {
                                    isUploadingAvatar = false
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                    ) {
                        Text("同步 QQ 头像", fontSize = 13.sp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = nickInput,
                    onValueChange = { nickInput = it },
                    label = { Text("昵称") },
                    singleLine = true,
                    enabled = !isCertified && !isSavingNick,
                    isError = nickInput.isNotEmpty() && !nickValidation.isValid,
                    supportingText = {
                        Text(
                            text =
                                if (nickInput.isNotEmpty() && !nickValidation.isValid) {
                                    nickValidation.errorMessage.orEmpty()
                                } else {
                                    "${nickValidation.graphemeCount} / $USER_NICKNAME_MAX_LENGTH"
                                },
                        )
                    },
                    modifier = Modifier.weight(1f),
                )

                val canSaveNick =
                    !isCertified &&
                        !isSavingNick &&
                        nickValidation.isValid &&
                        nickInput != serverNick

                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            isSavingNick = true
                            try {
                                val res = apiService.alterUserNickname(nickInput)
                                when {
                                    res.isSuccess -> {
                                        serverNick = nickInput
                                        UserSessionManager.save(context)
                                        Toast.makeText(context, "昵称已保存", Toast.LENGTH_SHORT).show()
                                    }

                                    res.isCertifiedRestricted -> {
                                        isCertified = true
                                        if (res.message.isNotBlank()) certifiedHintMsg = res.message
                                        Toast
                                            .makeText(
                                                context,
                                                res.message.ifBlank { "认证用户暂不支持直接修改昵称" },
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                    }

                                    else -> {
                                        Toast
                                            .makeText(
                                                context,
                                                res.message.ifBlank { "昵称修改失败" },
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                    }
                                }
                            } finally {
                                isSavingNick = false
                            }
                        }
                    },
                    enabled = canSaveNick,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    if (isSavingNick) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("保存")
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // 性别选择（服务端仅允许提交男/女）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "性别",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(
                        selected = gender == USER_GENDER_MALE,
                        enabled = !isSavingGender,
                        onClick = {
                            if (gender == USER_GENDER_MALE) return@FilterChip
                            scope.launch {
                                isSavingGender = true
                                try {
                                    val res = apiService.alterUserGender(USER_GENDER_MALE)
                                    if (res.isSuccess) {
                                        gender = USER_GENDER_MALE
                                        Toast.makeText(context, "性别已更新", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast
                                            .makeText(
                                                context,
                                                res.message.ifBlank { "性别修改失败" },
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                    }
                                } finally {
                                    isSavingGender = false
                                }
                            }
                        },
                        label = { Text("男") },
                    )
                    FilterChip(
                        selected = gender == USER_GENDER_FEMALE,
                        enabled = !isSavingGender,
                        onClick = {
                            if (gender == USER_GENDER_FEMALE) return@FilterChip
                            scope.launch {
                                isSavingGender = true
                                try {
                                    val res = apiService.alterUserGender(USER_GENDER_FEMALE)
                                    if (res.isSuccess) {
                                        gender = USER_GENDER_FEMALE
                                        Toast.makeText(context, "性别已更新", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast
                                            .makeText(
                                                context,
                                                res.message.ifBlank { "性别修改失败" },
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                    }
                                } finally {
                                    isSavingGender = false
                                }
                            }
                        },
                        label = { Text("女") },
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = canAlterBirthday && !isSavingBirthday) {
                            showBirthdayPicker = true
                        }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "生日",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = formatBirthdayDisplay(birthday),
                        style = MaterialTheme.typography.bodyMedium,
                        color =
                            if (canAlterBirthday) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            },
                    )
                    if (canAlterBirthday) {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_arrow_forward_ios),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            if (!canAlterBirthday) {
                Text(
                    text = birthdayHint.ifBlank { "一年内仅可修改一次生日" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        }
    }

    val cropSource = pendingCropBitmap
    if (cropSource != null) {
        AvatarCropDialog(
            bitmap = cropSource,
            onDismiss = { pendingCropBitmap = null },
            onConfirm = { croppedJpeg ->
                pendingCropBitmap = null
                scope.launch {
                    isUploadingAvatar = true
                    try {
                        uploadAvatarBytes(croppedJpeg)
                    } finally {
                        isUploadingAvatar = false
                    }
                }
            },
        )
    }

    if (showBirthdayPicker) {
        val currentYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
        val todayUtcMillis =
            remember {
                val now = Calendar.getInstance()
                Calendar
                    .getInstance(TimeZone.getTimeZone("UTC"))
                    .apply {
                        clear()
                        set(now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH))
                    }.timeInMillis
            }
        val datePickerState =
            rememberDatePickerState(
                initialSelectedDateMillis = birthdayToUtcMillis(birthday),
                yearRange = 1900..currentYear,
                selectableDates =
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= todayUtcMillis

                        override fun isSelectableYear(year: Int): Boolean = year in 1900..currentYear
                    },
            )

        DatePickerDialog(
            onDismissRequest = { showBirthdayPicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val selectedMillis = datePickerState.selectedDateMillis
                        showBirthdayPicker = false
                        if (selectedMillis != null) {
                            val selectedInt = utcMillisToBirthdayInt(selectedMillis)
                            if (selectedInt != birthday) {
                                pendingBirthday = selectedInt
                            }
                        }
                    },
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBirthdayPicker = false }) {
                    Text("取消")
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (pendingBirthday > 0) {
        AlertDialog(
            onDismissRequest = { pendingBirthday = 0 },
            title = { Text("确认修改生日") },
            text = {
                Text("将生日修改为 ${formatBirthdayDisplay(pendingBirthday)}？一年仅可修改一次，确认后立即生效。")
            },
            confirmButton = {
                TextButton(
                    enabled = !isSavingBirthday,
                    onClick = {
                        val target = pendingBirthday
                        pendingBirthday = 0
                        scope.launch {
                            isSavingBirthday = true
                            try {
                                val res = apiService.alterUserBirthday(target)
                                if (res.isSuccess) {
                                    birthday = target
                                    canAlterBirthday = false
                                    Toast.makeText(context, "生日已更新", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast
                                        .makeText(
                                            context,
                                            res.message.ifBlank { "生日修改失败" },
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                }
                            } finally {
                                isSavingBirthday = false
                            }
                        }
                    },
                ) {
                    Text("确认")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingBirthday = 0 }) {
                    Text("取消")
                }
            },
        )
    }
}

/**
 * 全屏圆形头像裁剪弹窗，支持单指拖动与双指缩放。
 */
@Composable
private fun AvatarCropDialog(
    bitmap: Bitmap,
    onDismiss: () -> Unit,
    onConfirm: (ByteArray) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    var isProcessing by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { if (!isProcessing) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Black),
        ) {
            val density = LocalDensity.current
            val containerW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
            val containerH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
            val cropMarginPx = with(density) { 28.dp.toPx() }
            val cropDiameter = (min(containerW, containerH) - cropMarginPx * 2f).coerceAtLeast(120f)

            val bitmapW = bitmap.width.toFloat().coerceAtLeast(1f)
            val bitmapH = bitmap.height.toFloat().coerceAtLeast(1f)
            // ContentScale.Fit 在容器中的基础显示尺寸
            val fitScale = min(containerW / bitmapW, containerH / bitmapH)
            val baseDisplayW = bitmapW * fitScale
            val baseDisplayH = bitmapH * fitScale
            // 保证图片短边至少覆盖裁剪圆直径
            val minZoom = max(cropDiameter / baseDisplayW, cropDiameter / baseDisplayH).coerceAtLeast(1f)
            val maxZoom = max(minZoom * MAX_AVATAR_CROP_ZOOM, minZoom + 1f)

            var zoom by remember(bitmap, minZoom) { mutableFloatStateOf(minZoom) }
            var offsetX by remember(bitmap, minZoom) { mutableFloatStateOf(0f) }
            var offsetY by remember(bitmap, minZoom) { mutableFloatStateOf(0f) }

            fun clampOffset(
                x: Float,
                y: Float,
                currentZoom: Float,
            ): Pair<Float, Float> {
                val maxX = ((baseDisplayW * currentZoom - cropDiameter) / 2f).coerceAtLeast(0f)
                val maxY = ((baseDisplayH * currentZoom - cropDiameter) / 2f).coerceAtLeast(0f)
                return x.coerceIn(-maxX, maxX) to y.coerceIn(-maxY, maxY)
            }

            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .pointerInput(bitmap, minZoom, maxZoom, cropDiameter) {
                            detectTransformGestures { _, pan, gestureZoom, _ ->
                                if (isProcessing) return@detectTransformGestures
                                val newZoom = (zoom * gestureZoom).coerceIn(minZoom, maxZoom)
                                val zoomRatio = if (zoom > 0f) newZoom / zoom else 1f
                                val (clampedX, clampedY) =
                                    clampOffset(
                                        x = offsetX * zoomRatio + pan.x,
                                        y = offsetY * zoomRatio + pan.y,
                                        currentZoom = newZoom,
                                    )
                                zoom = newZoom
                                offsetX = clampedX
                                offsetY = clampedY
                            }
                        },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "待裁剪头像",
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = zoom
                                scaleY = zoom
                                translationX = offsetX
                                translationY = offsetY
                            },
                )

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val radius = cropDiameter / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val circlePath =
                        Path().apply {
                            addOval(
                                Rect(
                                    left = center.x - radius,
                                    top = center.y - radius,
                                    right = center.x + radius,
                                    bottom = center.y + radius,
                                ),
                            )
                        }
                    clipPath(circlePath, clipOp = ClipOp.Difference) {
                        drawRect(Color.Black.copy(alpha = 0.62f))
                    }
                    drawCircle(
                        color = Color.White.copy(alpha = 0.9f),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }

            Row(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    enabled = !isProcessing,
                    onClick = onDismiss,
                ) {
                    Text("取消", color = Color.White)
                }
                Text(
                    text = "移动和缩放",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                FilledTonalButton(
                    enabled = !isProcessing,
                    onClick = {
                        scope.launch {
                            isProcessing = true
                            val bytes =
                                cropAndCompressAvatar(
                                    source = bitmap,
                                    fitScale = fitScale,
                                    zoom = zoom,
                                    offsetX = offsetX,
                                    offsetY = offsetY,
                                    cropDiameter = cropDiameter,
                                )
                            isProcessing = false
                            if (bytes != null) {
                                onConfirm(bytes)
                            } else {
                                Toast.makeText(context, "头像裁剪失败", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 16.dp),
                ) {
                    if (isProcessing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("确定")
                    }
                }
            }
        }
    }
}

private fun formatBirthdayDisplay(birthdayYyyyMmDd: Int): String {
    if (birthdayYyyyMmDd < 19000101) return "未设置"
    val year = birthdayYyyyMmDd / 10000
    val month = (birthdayYyyyMmDd % 10000) / 100
    val day = birthdayYyyyMmDd % 100
    if (month !in 1..12 || day !in 1..31) return "未设置"
    return String.format(Locale.ROOT, "%04d年%02d月%02d日", year, month, day)
}

private fun birthdayToUtcMillis(birthdayYyyyMmDd: Int): Long? {
    if (birthdayYyyyMmDd < 19000101) return null
    val year = birthdayYyyyMmDd / 10000
    val month = (birthdayYyyyMmDd % 10000) / 100
    val day = birthdayYyyyMmDd % 100
    if (month !in 1..12 || day !in 1..31) return null
    return Calendar
        .getInstance(TimeZone.getTimeZone("UTC"))
        .apply {
            clear()
            set(year, month - 1, day)
        }.timeInMillis
}

private fun utcMillisToBirthdayInt(utcMillis: Long): Int {
    val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utcMillis }
    val year = cal.get(Calendar.YEAR)
    val month = cal.get(Calendar.MONTH) + 1
    val day = cal.get(Calendar.DAY_OF_MONTH)
    return year * 10000 + month * 100 + day
}

private fun resolveQqNumberForAvatar(userProfile: UserProfile): String? {
    if (UserSession.loginType != 2) return null
    val candidates =
        listOf(
            userProfile.cookies["pt2gguin"],
            userProfile.cookies["uin"],
            userProfile.cookies["qqmusic_uin"],
            userProfile.uin,
        )
    for (raw in candidates) {
        val cleaned = raw?.trim()?.trimStart('o').orEmpty()
        if (cleaned.length in 5..12 && cleaned.all { it.isDigit() }) {
            return cleaned
        }
    }
    return null
}

/**
 * 拉取 640×640 QQ 头像并转为标准 JPEG 字节数组。
 */
private suspend fun downloadQqAvatarJpeg(qqNumber: String): ByteArray? =
    withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val url = URL("https://q1.qlogo.cn/g?b=qq&nk=$qqNumber&s=640")
            conn =
                (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    requestMethod = "GET"
                }
            if (conn.responseCode !in 200..299) return@withContext null
            val rawBytes = conn.inputStream.use { it.readBytes() }
            if (rawBytes.isEmpty()) return@withContext null
            val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return@withContext null
            try {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.toByteArray().takeIf { it.isNotEmpty() && it.size <= MAX_AVATAR_BYTES }
            } finally {
                bitmap.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

/**
 * 解码选中图片并按 EXIF 校正方向，控制解码尺寸在 2048px 以内。
 */
private suspend fun decodeOrientedAvatarBitmap(
    context: Context,
    uri: Uri,
): Bitmap? =
    withContext(Dispatchers.IO) {
        try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val opened =
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                    true
                } ?: false
            if (!opened || bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            var sampleSize = 1
            while (
                bounds.outWidth / sampleSize > MAX_AVATAR_DECODE_SIDE ||
                bounds.outHeight / sampleSize > MAX_AVATAR_DECODE_SIDE
            ) {
                sampleSize *= 2
            }

            val decoded =
                resolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(
                        it,
                        null,
                        BitmapFactory.Options().apply {
                            inSampleSize = sampleSize
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        },
                    )
                } ?: return@withContext null

            val rotation =
                try {
                    resolver.openInputStream(uri)?.use { stream ->
                        when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                            else -> 0f
                        }
                    } ?: 0f
                } catch (_: Exception) {
                    0f
                }

            if (rotation != 0f) {
                val matrix = Matrix().apply { postRotate(rotation) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

/**
 * 按裁剪框位置从原图截取正方形头像并压缩至 3 MB 以内的 JPEG。
 */
private suspend fun cropAndCompressAvatar(
    source: Bitmap,
    fitScale: Float,
    zoom: Float,
    offsetX: Float,
    offsetY: Float,
    cropDiameter: Float,
): ByteArray? =
    withContext(Dispatchers.IO) {
        try {
            val totalScale = (fitScale * zoom).coerceAtLeast(0.0001f)
            val cropSidePx = (cropDiameter / totalScale).roundToInt().coerceIn(1, min(source.width, source.height))
            val centerSrcX = source.width / 2f - offsetX / totalScale
            val centerSrcY = source.height / 2f - offsetY / totalScale
            val left = (centerSrcX - cropSidePx / 2f).roundToInt().coerceIn(0, (source.width - cropSidePx).coerceAtLeast(0))
            val top = (centerSrcY - cropSidePx / 2f).roundToInt().coerceIn(0, (source.height - cropSidePx).coerceAtLeast(0))

            val cropped = Bitmap.createBitmap(source, left, top, cropSidePx, cropSidePx)
            val finalBitmap =
                if (cropped.width > MAX_AVATAR_OUTPUT_SIDE) {
                    Bitmap.createScaledBitmap(cropped, MAX_AVATAR_OUTPUT_SIDE, MAX_AVATAR_OUTPUT_SIDE, true).also {
                        if (it !== cropped) cropped.recycle()
                    }
                } else {
                    cropped
                }

            try {
                var quality = 92
                var bytes: ByteArray
                do {
                    val out = ByteArrayOutputStream()
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    bytes = out.toByteArray()
                    quality -= 8
                } while (bytes.size > MAX_AVATAR_BYTES && quality >= 50)
                bytes.takeIf { it.isNotEmpty() && it.size <= MAX_AVATAR_BYTES }
            } finally {
                if (finalBitmap !== source) finalBitmap.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
