package com.chmod777.itantra.speechtext

import java.io.File

/** Loads the real token lists and Latin word lists the voices ship with. Tests run from the app folder. */
internal object Voices {
    val languages = listOf("hi", "bn", "gu", "kn", "ml", "mr", "or", "ta", "te", "en")
    private val cleaners = HashMap<String, SpeechTextCleaner>()

    fun vocabulary(language: String) = File("src/test/resources/voices/$language.txt").useLines(Charsets.UTF_8) { SpeechTextCleaner.vocabularyOf(it) }

    fun cleaner(language: String) = cleaners.getOrPut(language) {
        val words = File("src/main/assets/latin/$language.tsv")
        val lexicon = if (words.isFile) words.useLines(Charsets.UTF_8) { LatinLexicon.parse(it) } else LatinLexicon.EMPTY
        SpeechTextCleaner(language, vocabulary(language), lexicon)
    }

    fun say(language: String, text: String) = cleaner(language).clean(text).chunks.joinToString(" ")
}
