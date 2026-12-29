package com.yahia.yolosensor

/**
 * COCO class names (YOLO11) in English and clear Modern Standard Arabic, plus the spoken phrases.
 * The Arabic is written so that Arabic text-to-speech voices pronounce it correctly:
 * standard words (no dialect spellings), numbers written out with correct agreement,
 * and a damma on «بُعد» so it is read as "distance", not «بَعد» ("after").
 */
object Labels {
    val EN = arrayOf("person","bicycle","car","motorcycle","airplane","bus","train","truck","boat","traffic light","fire hydrant","stop sign","parking meter","bench","bird","cat","dog","horse","sheep","cow","elephant","bear","zebra","giraffe","backpack","umbrella","handbag","tie","suitcase","frisbee","skis","snowboard","sports ball","kite","baseball bat","baseball glove","skateboard","surfboard","tennis racket","bottle","wine glass","cup","fork","knife","spoon","bowl","banana","apple","sandwich","orange","broccoli","carrot","hot dog","pizza","donut","cake","chair","couch","potted plant","bed","dining table","toilet","tv","laptop","mouse","remote","keyboard","cell phone","microwave","oven","toaster","sink","refrigerator","book","clock","vase","scissors","teddy bear","hair drier","toothbrush")
    val AR = arrayOf("شخص","دراجة","سيارة","دراجة نارية","طائرة","حافلة","قطار","شاحنة","قارب","إشارة مرور","صنبور حريق","لافتة قف","عداد موقف","مقعد","طائر","قطة","كلب","حصان","خروف","بقرة","فيل","دب","حمار وحشي","زرافة","حقيبة ظهر","مظلة","حقيبة يد","ربطة عنق","حقيبة سفر","قرص طائر","زلاجات","لوح تزلج","كرة","طائرة ورقية","مضرب","قفاز","لوح تزلج بعجلات","لوح ركوب الأمواج","مضرب تنس","زجاجة","كأس","كوب","شوكة","سكين","ملعقة","وعاء","موزة","تفاحة","شطيرة","برتقالة","بروكلي","جزرة","نقانق","بيتزا","كعكة دونات","كعكة","كرسي","أريكة","نبتة","سرير","طاولة","مرحاض","شاشة","حاسوب محمول","فأرة حاسوب","جهاز تحكم","لوحة مفاتيح","هاتف","ميكروويف","فرن","محمصة","حوض","ثلاجة","كتاب","ساعة","مزهرية","مقص","دمية دب","مجفف شعر","فرشاة أسنان")

    /** typical real-world height in metres, for a rough distance from box height */
    val HEIGHT: Map<String, Float> = mapOf(
        "person" to 1.7f, "bicycle" to 1.1f, "car" to 1.5f, "motorcycle" to 1.2f, "bus" to 3.2f, "train" to 3.8f,
        "truck" to 3.2f, "traffic light" to 0.9f, "fire hydrant" to 0.7f, "stop sign" to 0.75f, "bench" to 0.9f,
        "cat" to 0.3f, "dog" to 0.55f, "horse" to 1.6f, "cow" to 1.4f, "sheep" to 0.8f, "chair" to 0.9f,
        "couch" to 0.9f, "bed" to 0.6f, "dining table" to 0.75f, "toilet" to 0.75f, "refrigerator" to 1.7f,
        "tv" to 0.6f, "laptop" to 0.25f, "suitcase" to 0.6f, "backpack" to 0.5f, "potted plant" to 0.6f,
        "bottle" to 0.25f, "cup" to 0.12f, "cell phone" to 0.15f, "umbrella" to 1.0f, "sink" to 0.9f,
        "oven" to 0.9f, "microwave" to 0.3f, "clock" to 0.3f, "book" to 0.25f, "vase" to 0.3f
    )
    val VEHICLES = setOf("car", "bus", "truck", "motorcycle", "bicycle", "train")

    /** obstacles found by the depth model, which has no class names */
    fun kind(k: Int, en: Boolean) = if (en) arrayOf("something", "a wall", "a pole")[k] else arrayOf("شيء", "جدار", "عمود")[k]
    fun kindShort(k: Int, en: Boolean) = if (en) arrayOf("obstacle", "wall", "pole")[k] else arrayOf("عائق", "جدار", "عمود")[k]

    fun name(c: Int, en: Boolean) = if (c in EN.indices) (if (en) EN[c] else AR[c]) else "?"

    /** pos: 0 = left, 1 = ahead, 2 = right */
    fun where(pos: Int, en: Boolean) = if (en) arrayOf("on your left", "right in front of you", "on your right")[pos]
                                       else arrayOf("على يسارك", "أمامك مباشرة", "على يمينك")[pos]

    // خطوة is feminine, so 3–10 take the masculine form of the number (ثلاث خطوات … عشر خطوات)
    private val STEPS = arrayOf("", "خطوة واحدة", "خطوتين", "ثلاث خطوات", "أربع خطوات", "خمس خطوات", "ست خطوات",
        "سبع خطوات", "ثماني خطوات", "تسع خطوات", "عشر خطوات")
    // متر is masculine, so 3–10 take the feminine form (ثلاثة أمتار), genitive after «نحو»
    private val ONES = arrayOf("", "واحد", "اثنين", "ثلاثة", "أربعة", "خمسة", "ستة", "سبعة", "ثمانية", "تسعة", "عشرة")
    private val TENS = arrayOf("", "عشرة", "عشرين", "ثلاثين", "أربعين", "خمسين", "ستين", "سبعين", "ثمانين", "تسعين")

    /** a whole number of metres, written out, as it follows «على بُعد نحو» */
    fun metres(n: Int): String = when {
        n <= 1 -> "متر واحد"
        n == 2 -> "مترين"
        n <= 10 -> "${ONES[n]} أمتار"
        n == 11 -> "أحد عشر مترًا"
        n == 12 -> "اثني عشر مترًا"
        n < 20 -> "${ONES[n - 10]} عشر مترًا"
        n < 100 && n % 10 == 0 -> "${TENS[n / 10]} مترًا"
        n < 100 -> "${ONES[n % 10]} و${TENS[n / 10]} مترًا"
        else -> "مئة متر"
    }

    /** distance in walking steps (~0.7 m), friendlier for blind users than metres */
    fun far(d: Float, en: Boolean): String {
        val steps = Math.max(1, Math.round(d / 0.7f))
        if (en) return when {
            steps == 1 -> "one step away"
            steps <= 10 -> "$steps steps away"
            else -> "about ${Math.round(d)} meters away"
        }
        if (steps <= 10) return "على بُعد ${STEPS[steps]}"
        val m = if (d < 12.5f) Math.round(d) else Math.round(d / 5f) * 5   // 8 … 12, then 15, 20…
        return "على بُعد نحو ${metres(m)}"
    }
}
