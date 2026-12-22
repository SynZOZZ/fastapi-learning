import Foundation

/// COCO class names (YOLO11) in English and friendly Egyptian Arabic, plus helpers for spoken phrases.
enum Labels {
    static let EN = ["person","bicycle","car","motorcycle","airplane","bus","train","truck","boat","traffic light","fire hydrant","stop sign","parking meter","bench","bird","cat","dog","horse","sheep","cow","elephant","bear","zebra","giraffe","backpack","umbrella","handbag","tie","suitcase","frisbee","skis","snowboard","sports ball","kite","baseball bat","baseball glove","skateboard","surfboard","tennis racket","bottle","wine glass","cup","fork","knife","spoon","bowl","banana","apple","sandwich","orange","broccoli","carrot","hot dog","pizza","donut","cake","chair","couch","potted plant","bed","dining table","toilet","tv","laptop","mouse","remote","keyboard","cell phone","microwave","oven","toaster","sink","refrigerator","book","clock","vase","scissors","teddy bear","hair drier","toothbrush"]
    static let AR = ["شخص","عجلة","عربية","موتوسيكل","طيارة","أتوبيس","قطر","عربية نقل","مركب","إشارة مرور","حنفية حريق","علامة قف","عداد ركن","دكة","عصفورة","قطة","كلب","حصان","خروف","بقرة","فيل","دب","حمار وحشي","زرافة","شنطة ضهر","شمسية","شنطة إيد","كرافتة","شنطة سفر","فريزبي","زلاجات","لوح تزلج","كورة","طيارة ورق","مضرب","جوانتي","سكيت بورد","لوح ركمجة","مضرب تنس","إزازة","كاس","كوباية","شوكة","سكينة","معلقة","طبق","موزة","تفاحة","ساندوتش","برتقانة","بروكلي","جزرة","هوت دوج","بيتزا","دونات","كيكة","كرسي","كنبة","زرع","سرير","ترابيزة","تواليت","شاشة","لابتوب","ماوس","ريموت","كيبورد","موبايل","ميكروويف","فرن","محمصة","حوض","تلاجة","كتاب","ساعة","فازة","مقص","دبدوب","سشوار","فرشة سنان"]

    /// typical real-world height in metres, for a rough distance from box height
    static let HEIGHT: [String: Float] = [
        "person": 1.7, "bicycle": 1.1, "car": 1.5, "motorcycle": 1.2, "bus": 3.2, "train": 3.8,
        "truck": 3.2, "traffic light": 0.9, "fire hydrant": 0.7, "stop sign": 0.75, "bench": 0.9,
        "cat": 0.3, "dog": 0.55, "horse": 1.6, "cow": 1.4, "sheep": 0.8, "chair": 0.9,
        "couch": 0.9, "bed": 0.6, "dining table": 0.75, "toilet": 0.75, "refrigerator": 1.7,
        "tv": 0.6, "laptop": 0.25, "suitcase": 0.6, "backpack": 0.5, "potted plant": 0.6,
        "bottle": 0.25, "cup": 0.12, "cell phone": 0.15, "umbrella": 1.0, "sink": 0.9,
        "oven": 0.9, "microwave": 0.3, "clock": 0.3, "book": 0.25, "vase": 0.3
    ]
    static let VEHICLES: Set<String> = ["car", "bus", "truck", "motorcycle", "bicycle", "train"]
    static let IMPORTANT: Set<String> = ["wall","pole","obstacle","person","car","bus","truck","motorcycle","bicycle","train","traffic light","stop sign","bench","chair","couch","dining table","bed","toilet","dog","cat","potted plant","fire hydrant","suitcase","refrigerator","sink","tv"]

    static func name(_ c: Int, en: Bool) -> String {
        guard c >= 0 && c < EN.count else { return "?" }
        return en ? EN[c] : AR[c]
    }
    /// obstacles found by the depth sensor/model, which have no class name
    static func kind(_ k: Int, en: Bool) -> String { en ? ["something", "a wall", "a pole"][k] : ["حاجة", "حيطة", "عمود"][k] }
    static func kindShort(_ k: Int, en: Bool) -> String { en ? ["obstacle", "wall", "pole"][k] : ["عائق", "حيطة", "عمود"][k] }

    /// pos: 0 = left, 1 = ahead, 2 = right
    static func whereIs(_ pos: Int, en: Bool) -> String {
        en ? ["on your left", "right in front of you", "on your right"][pos] : ["على شمالك", "قدامك", "على يمينك"][pos]
    }

    /// distance in walking steps (~0.7 m), friendlier for blind users than metres
    static func far(_ d: Float, en: Bool) -> String {
        let steps = max(1, Int((d / 0.7).rounded()))
        if en {
            if steps == 1 { return "one step away" }
            if steps <= 10 { return "\(steps) steps away" }
            return "about \(Int(d.rounded())) meters away"
        }
        let w = ["", "خطوة واحدة", "خطوتين", "تلات خطوات", "أربع خطوات", "خمس خطوات", "ست خطوات",
                 "سبع خطوات", "تمن خطوات", "تسع خطوات", "عشر خطوات"]
        return steps <= 10 ? "على بعد \(w[steps])" : "على بعد حوالي \(Int(d.rounded())) متر"
    }
}
