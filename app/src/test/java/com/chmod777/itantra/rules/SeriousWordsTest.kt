package com.chmod777.itantra.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SeriousWordsTest {
    private fun list(language: String) = File("src/main/assets/serious/$language.txt").let { if (it.exists()) it else File("app/src/main/assets/serious/$language.txt") }.readText()
    private fun check(language: String) = if (language == "en") SeriousWords.of(list("en")) else SeriousWords.of(list(language), list("en"))

    private val serious = mapOf(
        "en" to listOf("Help me please", "There was an accident on the bridge", "Papa is not waking up", "I can't breathe", "Come quickly, he is hurt", "Take her to the hospital, she is in pain", "bachao bachao", "The house is on fire!", "We are traped under the wall"),
        "hi" to listOf("बचाओ!", "पापा बेहोश हो गए हैं", "जल्दी आओ, चोट लगी है", "घर में आग लग गई", "उनको सांस नहीं आ रही", "डॉक्टर को अस्पताल भेजो", "Please मदद करो", "एक्सीडेन्ट हो गया"),
        "gu" to listOf("મને બચાવો", "અકસ્માત થયો છે", "આગ લાગી છે", "જલ્દી આવો, લોહી નીકળે છે", "હોસ્પિટલમાં ડોક્ટર નથી"),
        "mr" to listOf("मला वाचवा", "इथे अपघात झाला आहे", "आई बेशुद्ध पडली", "लवकर या, खूप रक्त", "साप चावला आहे"),
        "bn" to listOf("আমাকে বাঁচাও", "এখানে দুর্ঘটনা হয়েছে", "বাবা অজ্ঞান হয়ে গেছে", "তাড়াতাড়ি হাসপাতালে নিয়ে চলো", "বাড়িতে আগুন লেগেছে"),
        "ta" to listOf("என்னை காப்பாத்துங்க", "இங்க விபத்து நடந்துருச்சு", "அப்பா மயங்கி விழுந்துட்டார்", "சீக்கிரம் வாங்க, ரத்தம்", "வீட்டில் தீப்பிடிச்சிருச்சு"),
        "te" to listOf("నన్ను కాపాడండి", "ఇక్కడ యాక్సిడెంట్ అయింది", "నాన్నకు స్పృహ లేదు", "త్వరగా ఆసుపత్రికి రండి", "ఇంట్లో మంటలు అంటుకున్నాయి"),
        "kn" to listOf("ನನ್ನನ್ನು ಕಾಪಾಡಿ", "ಇಲ್ಲಿ ಅಪಘಾತ ಆಗಿದೆ", "ಅಪ್ಪನಿಗೆ ಪ್ರಜ್ಞೆ ಇಲ್ಲ", "ಬೇಗ ಆಸ್ಪತ್ರೆಗೆ ಬನ್ನಿ", "ಮನೆಗೆ ಬೆಂಕಿ ಬಿದ್ದಿದೆ"),
        "ml" to listOf("എന്നെ രക്ഷിക്കൂ", "ഇവിടെ ഒരു ആക്സിഡന്റ് നടന്നു", "അച്ഛന് ബോധമില്ല", "വേഗം ആശുപത്രിയിൽ വരൂ", "വീടിന് തീപിടിച്ചു"),
        "or" to listOf("ମୋତେ ବଞ୍ଚାଅ", "ଏଠାରେ ଦୁର୍ଘଟଣା ହୋଇଛି", "ବାପା ଅଚେତ ହୋଇଗଲେ", "ଶୀଘ୍ର ଡାକ୍ତରଖାନାକୁ ଆସ", "ଘରେ ନିଆଁ ଲାଗିଛି"),
    )

    private val calm = mapOf(
        "en" to listOf("Are you coming home for dinner?", "Buy milk and bread", "I am dying of laughter", "We watched a movie about an earthquake", "The doctor's shop is next to ours", "I had a fire drill at school yesterday", "Can you help with my homework", "The match was great", "I reached the hospital canteen for lunch", ""),
        "hi" to listOf("खाना खा लिया क्या?", "मैं घर पहुंच गया", "कल स्कूल की छुट्टी है", "भूकंप वाली फिल्म देखी", "डॉक्टर साहब का घर कहां है", "जल्दी सो जाओ"),
        "gu" to listOf("તમે જમ્યા?", "હું ઘરે પહોંચી ગયો", "કાલે શાળામાં રજા છે", "ભૂકંપની ફિલ્મ જોઈ"),
        "mr" to listOf("जेवण झालं का?", "मी घरी पोहोचलो", "उद्या शाळेला सुट्टी आहे", "भूकंपावरचा सिनेमा पाहिला"),
        "bn" to listOf("তুমি কি খেয়েছ?", "আমি বাড়ি পৌঁছে গেছি", "কাল স্কুল ছুটি", "ভূমিকম্প নিয়ে সিনেমা দেখলাম"),
        "ta" to listOf("சாப்பிட்டீங்களா?", "நான் வீட்டுக்கு வந்துட்டேன்", "நாளைக்கு பள்ளி விடுமுறை", "பூகம்பம் பத்தி ஒரு படம் பார்த்தேன்"),
        "te" to listOf("భోజనం చేశారా?", "నేను ఇంటికి వచ్చేశాను", "రేపు స్కూల్ సెలవు", "భూకంపం గురించి సినిమా చూశాను"),
        "kn" to listOf("ಊಟ ಆಯ್ತಾ?", "ನಾನು ಮನೆಗೆ ಬಂದೆ", "ನಾಳೆ ಶಾಲೆಗೆ ರಜೆ", "ಭೂಕಂಪದ ಬಗ್ಗೆ ಸಿನಿಮಾ ನೋಡಿದೆ"),
        "ml" to listOf("ഊണ് കഴിച്ചോ?", "ഞാൻ വീട്ടിൽ എത്തി", "നാളെ സ്കൂൾ അവധിയാണ്", "ഭൂകമ്പം പറ്റിയ സിനിമ കണ്ടു"),
        "or" to listOf("ଖାଇଲ କି?", "ମୁଁ ଘରେ ପହଞ୍ଚିଗଲି", "ଆସନ୍ତା ଦିନ ସ୍କୁଲ ଛୁଟି", "ଭୂମିକମ୍ପ ଉପରେ ସିନେମା ଦେଖିଲି"),
    )

    @Test
    fun `serious messages are noticed in all ten languages`() {
        assertEquals(10, serious.size)
        val missed = serious.flatMap { (language, texts) -> texts.filterNot { check(language).isSerious(it) }.map { "$language: $it" } }
        assertEquals(emptyList<String>(), missed)
    }

    @Test
    fun `everyday messages stay everyday`() {
        assertEquals(10, calm.size)
        val wrong = calm.flatMap { (language, texts) -> texts.filter { check(language).isSerious(it) }.map { "$language: $it" } }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `every list has all three parts, and a spelling written another way still counts`() {
        serious.keys.forEach { language -> listOf("[strong]", "[weak]", "[calm]").forEach { assertTrue("$language $it", it in list(language)) } }
        val words = SeriousWords.of("[strong]\nज़हर, fire broke out, hospital*\n[weak]\nhurry\n[calm]\nfilm")
        assertTrue(words.isSerious("ज\u093Cहर"))
        assertTrue(words.isSerious("जहर"))
        assertTrue(words.isSerious("FIRE, broke... out!"))
        assertTrue(words.isSerious("hospitals"))
        assertTrue("one wrong letter in a long word", words.isSerious("hospitel"))
        assertFalse("never in a short one", words.isSerious("file broke out"))
        assertFalse("one weak word", words.isSerious("hurry"))
        assertFalse("the same weak word twice is still one", words.isSerious("hurry hurry"))
        assertFalse(words.isSerious("the film about a hospital"))
        assertTrue(words.isSerious("no film, fire broke out near the hospital"))
    }
}
