package org.melodist.model

import kotlinx.serialization.Serializable

@Serializable
data class SongCreditPerson(
    val name: String,
    val mid: String = "",
    val id: Long = 0L,
    val title: String = "",
)

@Serializable
data class SongCredits(
    val lyricists: List<SongCreditPerson> = emptyList(),
    val composers: List<SongCreditPerson> = emptyList(),
    val arrangers: List<SongCreditPerson> = emptyList(),
    val producers: List<SongCreditPerson> = emptyList(),
    val genre: String = "",
    val language: String = "",
    val companyName: String = "",
) {
    val isEmpty: Boolean
        get() =
            lyricists.isEmpty() &&
                composers.isEmpty() &&
                arrangers.isEmpty() &&
                producers.isEmpty() &&
                genre.isBlank() &&
                language.isBlank() &&
                companyName.isBlank()

    fun displayRows(): List<Pair<String, String>> =
        buildList {
            if (lyricists.isNotEmpty()) {
                add("作词" to lyricists.joinToString(" / ") { it.name })
            }
            if (composers.isNotEmpty()) {
                add("作曲" to composers.joinToString(" / ") { it.name })
            }
            if (arrangers.isNotEmpty()) {
                add("编曲" to arrangers.joinToString(" / ") { it.name })
            }
            if (producers.isNotEmpty()) {
                add("制作人" to producers.joinToString(" / ") { it.name })
            }
            val style = listOf(genre, language).filter { it.isNotBlank() }.joinToString(" · ")
            if (style.isNotBlank()) {
                add("流派 / 语种" to style)
            }
            if (companyName.isNotBlank()) {
                add("唱片公司" to companyName)
            }
        }
}
