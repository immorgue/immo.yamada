package immo.yamada

internal enum class WidgetKind(
    val type: Int,
    val key: String,
    val colorOsSize: Int,
    val label: Int,
    private val englishLabel: String,
    private val russianLabel: String,
    private val chineseLabel: String,
    private val koreanLabel: String,
) {
    PHOTO(0x4C4F434C, "photo", 10, R.string.photo, "Photo", "Фото", "照片", "사진"),
    TEXT(0x4C4F434D, "text", 5, R.string.custom_text, "Custom text", "Свой текст", "自定义文字", "사용자 지정 텍스트"),
    COLLAGE(0x4C4F434E, "collage", 5, R.string.collage, "Photo collage", "Фотоколлаж", "照片拼贴", "사진 콜라주"),
    CALENDAR(0x4C4F434F, "calendar", 5, R.string.calendar, "Calendar", "Календарь", "日历", "캘린더"),
    APP_SHORTCUT(0x4C4F4350, "app_shortcut", 10, R.string.app_shortcut, "App shortcut", "Приложение", "应用快捷方式", "앱 바로가기");

    val url = "lockery://immo.yamada/$key"
    val wide get() = colorOsSize == 5

    fun systemLabel(language: String) = when (language) {
        "ru" -> russianLabel
        "zh" -> chineseLabel
        "ko" -> koreanLabel
        else -> englishLabel
    }
}
