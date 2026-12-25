package com.example.agent

/**
 * Unknown-caller reply texts (English / Marathi / Hindi) and hard limits:
 * at most 2 call replies and 1 thank-you per number in 24h, 10 texts per hour.
 */
object Replies {
    const val MAX_CALL_REPLIES = 2
    const val HOURLY_TEXT_LIMIT = 10

    const val FIRST_EN = "Hello! Sorry I missed you, I'm busy at work right now. Your call matters. " +
        "Could you share your name and reason? I'll get back to you soon. (Auto-reply)"
    const val SECOND_EN = "Hello again, sorry to keep you waiting. If it's urgent, please reply URGENT " +
        "with a short note so it gets noticed quickly. (Auto-reply)"
    const val IMPORTANT_EN = "Thank you for explaining. Your message is marked important and " +
        "I'll call you back as soon as I can. Take care! (Auto-reply)"
    const val ROUTINE_EN = "Thanks so much for the details! Your message is noted. " +
        "Wishing you a lovely day. (Auto-reply)"
    const val DELIVERY_EN = "Thank you for bringing it! Please leave it at reception or security " +
        "if you can, or reply with a time that suits you. (Auto-reply)"

    const val FIRST_MR = "नमस्कार! कामात व्यस्त असल्याने तुमचा कॉल उचलता आला नाही, क्षमस्व. " +
        "कृपया तुमचे नाव आणि कारण सांगा. लवकरच संपर्क करेन. (ऑटो-रिप्लाय)"
    const val SECOND_MR = "पुन्हा नमस्कार! तुम्हाला थांबवल्याबद्दल माफ करा. गरजेचे असेल तर URGENT लिहून " +
        "छोटा संदेश पाठवा, मी लवकर पाहीन. (ऑटो-रिप्लाय)"
    const val IMPORTANT_MR = "समजावून सांगितल्याबद्दल धन्यवाद. तुमचा संदेश महत्त्वाचा म्हणून नोंदवला आहे, " +
        "मी लवकरच कॉल करेन. काळजी घ्या! (ऑटो-रिप्लाय)"
    const val ROUTINE_MR = "माहिती दिल्याबद्दल खूप धन्यवाद! तुमचा संदेश नोंदवला आहे. " +
        "तुमचा दिवस चांगला जावो. (ऑटो-रिप्लाय)"
    const val DELIVERY_MR = "वस्तू आणल्याबद्दल धन्यवाद! शक्य असल्यास रिसेप्शन किंवा सिक्युरिटीकडे ठेवा, " +
        "किंवा तुम्हाला सोयीची वेळ कळवा. (ऑटो-रिप्लाय)"

    const val FIRST_HI = "नमस्ते! अभी काम में व्यस्त होने के कारण आपका कॉल नहीं उठ सका, क्षमा करें। " +
        "कृपया अपना नाम और कारण बताइए। जल्द ही संपर्क होगा। (ऑटो-रिप्लाई)"
    const val SECOND_HI = "नमस्ते दोबारा! माफ़ कीजिए, आपको इंतज़ार कराना पड़ा। अगर बात ज़रूरी है तो कृपया " +
        "URGENT लिखकर छोटा संदेश भेजें ताकि मैं जल्द देख सकूँ। (ऑटो-रिप्लाई)"
    const val IMPORTANT_HI = "समझाने के लिए धन्यवाद। आपका संदेश ज़रूरी के रूप में दर्ज है, मैं जल्द ही " +
        "आपको कॉल करूँगा। अपना ध्यान रखें! (ऑटो-रिप्लाई)"
    const val ROUTINE_HI = "जानकारी के लिए बहुत धन्यवाद! आपका संदेश नोट कर लिया है। " +
        "आपका दिन शुभ हो। (ऑटो-रिप्लाई)"
    const val DELIVERY_HI = "डिलीवरी लाने के लिए धन्यवाद! कृपया रिसेप्शन या सिक्योरिटी पर छोड़ दें, " +
        "या अपनी सुविधा का समय बता दें। (ऑटो-रिप्लाई)"

    private fun pick(lang: String, en: String, mr: String, hi: String): String = when (lang) {
        "mr" -> mr
        "hi" -> hi
        else -> en
    }

    fun first(lang: String): String = pick(lang, FIRST_EN, FIRST_MR, FIRST_HI)

    fun second(lang: String): String = pick(lang, SECOND_EN, SECOND_MR, SECOND_HI)

    /** Thank-you sent once after the caller's reply; null for spam/unknown labels. */
    fun followUp(lang: String, label: String): String? = when (label) {
        "important" -> pick(lang, IMPORTANT_EN, IMPORTANT_MR, IMPORTANT_HI)
        "routine" -> pick(lang, ROUTINE_EN, ROUTINE_MR, ROUTINE_HI)
        "delivery" -> pick(lang, DELIVERY_EN, DELIVERY_MR, DELIVERY_HI)
        else -> null
    }
}
