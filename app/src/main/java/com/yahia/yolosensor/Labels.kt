package com.yahia.yolosensor

/** COCO class names (YOLO11) in English and friendly Egyptian Arabic, plus helpers for spoken phrases. */
object Labels {
    val EN = arrayOf("person","bicycle","car","motorcycle","airplane","bus","train","truck","boat","traffic light","fire hydrant","stop sign","parking meter","bench","bird","cat","dog","horse","sheep","cow","elephant","bear","zebra","giraffe","backpack","umbrella","handbag","tie","suitcase","frisbee","skis","snowboard","sports ball","kite","baseball bat","baseball glove","skateboard","surfboard","tennis racket","bottle","wine glass","cup","fork","knife","spoon","bowl","banana","apple","sandwich","orange","broccoli","carrot","hot dog","pizza","donut","cake","chair","couch","potted plant","bed","dining table","toilet","tv","laptop","mouse","remote","keyboard","cell phone","microwave","oven","toaster","sink","refrigerator","book","clock","vase","scissors","teddy bear","hair drier","toothbrush")
    val AR = arrayOf("شخص","عجلة","عربية","موتوسيكل","طيارة","أتوبيس","قطر","عربية نقل","مركب","إشارة مرور","حنفية حريق","علامة قف","عداد ركن","دكة","عصفورة","قطة","كلب","حصان","خروف","بقرة","فيل","دب","حمار وحشي","زرافة","شنطة ضهر","شمسية","شنطة إيد","كرافتة","شنطة سفر","فريزبي","زلاجات","لوح تزلج","كورة","طيارة ورق","مضرب","جوانتي","سكيت بورد","لوح ركمجة","مضرب تنس","إزازة","كاس","كوباية","شوكة","سكينة","معلقة","طبق","موزة","تفاحة","ساندوتش","برتقانة","بروكلي","جزرة","هوت دوج","بيتزا","دونات","كيكة","كرسي","كنبة","زرع","سرير","ترابيزة","تواليت","شاشة","لابتوب","ماوس","ريموت","كيبورد","موبايل","ميكروويف","فرن","محمصة","حوض","تلاجة","كتاب","ساعة","فازة","مقص","دبدوب","سشوار","فرشة سنان")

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
    fun kind(k: Int, en: Boolean) = if (en) arrayOf("something", "a wall", "a pole")[k] else arrayOf("حاجة", "حيطة", "عمود")[k]
    fun kindShort(k: Int, en: Boolean) = if (en) arrayOf("obstacle", "wall", "pole")[k] else arrayOf("عائق", "حيطة", "عمود")[k]

    fun name(c: Int, en: Boolean) = if (c in EN.indices) (if (en) EN[c] else AR[c]) else "?"

    /** pos: 0 = left, 1 = ahead, 2 = right */
    fun where(pos: Int, en: Boolean) = if (en) arrayOf("on your left", "right in front of you", "on your right")[pos]
                                       else arrayOf("على شمالك", "قدامك", "على يمينك")[pos]

    /** distance in walking steps (~0.7 m), friendlier for blind users than metres */
    fun far(d: Float, en: Boolean): String {
        val steps = Math.max(1, Math.round(d / 0.7f))
        if (en) return when {
            steps == 1 -> "one step away"
            steps <= 10 -> "$steps steps away"
            else -> "about ${Math.round(d)} meters away"
        }
        val w = arrayOf("", "خطوة واحدة", "خطوتين", "تلات خطوات", "أربع خطوات", "خمس خطوات", "ست خطوات",
            "سبع خطوات", "تمن خطوات", "تسع خطوات", "عشر خطوات")
        return if (steps <= 10) "على بعد ${w[steps]}" else "على بعد حوالي ${Math.round(d)} متر"
    }
}
