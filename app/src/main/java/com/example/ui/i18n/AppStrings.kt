package com.example.ui.i18n

import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale

enum class AppLanguage(
    val code: String,
    val nativeName: String,
    val englishName: String
) {
    SYSTEM("system", "System Default", "System Default"),
    EN("en", "English", "English"),
    RO("ro", "Română", "Romanian"),
    RU("ru", "Русский", "Russian"),
    UK("uk", "Українська", "Ukrainian"),
    ES("es", "Español", "Spanish"),
    FR("fr", "Français", "French"),
    DE("de", "Deutsch", "German"),
    IT("it", "Italiano", "Italian"),
    PT("pt", "Português", "Portuguese"),
    PL("pl", "Polski", "Polish"),
    TR("tr", "Türkçe", "Turkish"),
    BG("bg", "Български", "Bulgarian"),
    HU("hu", "Magyar", "Hungarian"),
    CS("cs", "Čeština", "Czech"),
    SK("sk", "Slovenčina", "Slovak"),
    SR("sr", "Српски", "Serbian"),
    HR("hr", "Hrvatski", "Croatian"),
    NL("nl", "Nederlands", "Dutch"),
    SV("sv", "Svenska", "Swedish"),
    NO("no", "Norsk", "Norwegian"),
    DA("da", "Dansk", "Danish"),
    FI("fi", "Suomi", "Finnish"),
    EL("el", "Ελληνικά", "Greek"),
    AR("ar", "العربية", "Arabic"),
    HE("he", "עברית", "Hebrew"),
    FA("fa", "فارسی", "Persian"),
    HI("hi", "हिन्दी", "Hindi"),
    BN("bn", "বাংলা", "Bengali"),
    ID("id", "Bahasa Indonesia", "Indonesian"),
    MS("ms", "Bahasa Melayu", "Malay"),
    VI("vi", "Tiếng Việt", "Vietnamese"),
    TH("th", "ไทย", "Thai"),
    ZH("zh", "中文 (简体)", "Chinese (Simplified)"),
    ZH_TW("zh-TW", "中文 (繁體)", "Chinese (Traditional)"),
    JA("ja", "日本語", "Japanese"),
    KO("ko", "한국어", "Korean"),
    KK("kk", "Қазақша", "Kazakh"),
    UZ("uz", "Oʻzbekcha", "Uzbek"),
    AZ("az", "Azərbaycanca", "Azerbaijani"),
    KA("ka", "ქართული", "Georgian"),
    HY("hy", "Հայերեն", "Armenian");

    companion object {
        fun fromCode(code: String): AppLanguage {
            return entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: SYSTEM
        }
    }
}

data class AppStrings(
    val appName: String = "Video Downloader",
    val tabTask: String = "Task",
    val tabDownload: String = "Download",
    val tabLibrary: String = "Library",
    val subtabWebpage: String = "Webpage URL",
    val subtabStreamLink: String = "Stream / Link",
    val formatVideoMp4: String = "Video (MP4)",
    val formatAudioMp3: String = "Audio (MP3)",
    val filenameHint: String = "Custom file name (optional)",
    val btnOpenExtract: String = "Open page & Extract media",
    val btnStartDownload: String = "Start Download",
    val videoPlatformsTitle: String = "Video Platforms (MP4)",
    val audioPlatformsTitle: String = "Audio Platforms (MP3 / M4A)",
    val whyDownloadFailed: String = "Why download failed?",
    val saveToLabel: String = "Save to:",
    val availableSpaceLabel: String = "Available space:",
    val downloadWarning: String = "Tip: Keep the download notification active or disable battery optimization for uninterrupted long downloads.",
    val downloadList: String = "Download list",
    val pauseAll: String = "Pause all",
    val resumeAll: String = "Resume all",
    val pause: String = "Pause",
    val resume: String = "Resume",
    val retry: String = "Retry",
    val cancel: String = "Cancel",
    val noActiveDownloads: String = "No active downloads",
    val noActiveDownloadsDesc: String = "Open a webpage or paste an MP4, M3U8, or MPD link in the Task tab.",
    val allFilter: String = "All",
    val noLibraryFiles: String = "No downloaded videos yet",
    val noLibraryFilesDesc: String = "Completed MP4 videos will appear here.",
    val play: String = "Play",
    val share: String = "Share",
    val delete: String = "Delete",
    val settingsTitle: String = "Settings",
    val sectionGeneral: String = "General",
    val languageTitle: String = "Language",
    val selectLanguage: String = "Select language",
    val searchLanguageHint: String = "Search language...",
    val sectionDownload: String = "Download",
    val saveDirectory: String = "Save directory",
    val chooseCustomFolderSd: String = "Choose SD card / USB SSD…",
    val sdCardDefaultName: String = "SD / USB",
    val changeFolderShort: String = "Change",
    val autoCloseTitle: String = "Auto-close webpage when detecting media",
    val autoCloseSubtitle: String = "If disabled, app keeps the browser open so you can choose more streams",
    val maxConnectionsTitle: String = "Download max connections",
    val soundNotifyTitle: String = "Enable sound notification",
    val soundNotifySubtitle: String = "Sound notify when download is complete or an error occurs",
    val vibrateNotifyTitle: String = "Enable vibrate notification",
    val vibrateNotifySubtitle: String = "Vibrate notify when download is complete or an error occurs",
    val sectionIgnoreUrls: String = "Ignore URL list (for ads, etc)",
    val predefinedIgnoreTitle: String = "Predefined ignore links",
    val customIgnoreTitle: String = "Custom ignore links",
    val sectionSupport: String = "System & Support",
    val batteryOptTitle: String = "Battery optimization",
    val batteryOptSubtitle: String = "Allow uninterrupted background downloads",
    val emailTitle: String = "Email",
    val emailSubtitle: String = "Send feedback or report a site compatibility issue",
    val close: String = "Close",
    val save: String = "Save",
    val done: String = "Done",
    val gotIt: String = "Got it",
    val playMediaPrompt: String = "Play video on page to capture stream…",
    val detectedStreams: String = "Detected media streams",
    val statusQueued: String = "Queued...",
    val statusExtracting: String = "Analyzing stream...",
    val statusMuxingAudio: String = "Extracting audio...",
    val statusMuxingVideo: String = "Merging MP4...",
    val statusPaused: String = "Paused",
    val statusFailed: String = "Failed",
    val statusDownloadingVideo: String = "Downloading video",
    val statusDownloadingAudio: String = "Downloading audio",
    val selectQuality: String = "Select quality",
    val checkingQualities: String = "Checking available qualities…",
    val qualityBest: String = "Best",
    val qualityHigh: String = "High",
    val qualityGood: String = "Good",
    val qualityNormal: String = "Standard",
    val qualityMedium: String = "Medium",
    val qualityLow: String = "Low",
    val qualityOriginal: String = "Original quality",
    val downloadNow: String = "Download",
    val probingQuality: String = "Checking quality…",
    val desktopMode: String = "Desktop mode",
    val mobileMode: String = "Mobile mode",
    val pageLoadFailedTitle: String = "Page failed to load",
    val blankPageHint: String = "Page looks blank or blocked on mobile view.",
    val tryDesktopMode: String = "Try Desktop mode",
    val clearCacheReload: String = "Clear cache & reload",
    val openInBrowser: String = "Open in browser",
    val audioLanguageLabel: String = "Audio language",
    val audioLanguagesShort: String = "audio langs",
    val remainingTimeLabel: String = "Remaining:",
    val downloadedLabel: String = "Downloaded:",
    val segmentsLabel: String = "segments",
    val drmProtectedHint: String = "DRM protected",
    val drmProtectedToast: String = "This stream uses hardware Widevine DRM protection and cannot be downloaded.",
    val systemDefaultLabel: String = "System Default",
    val activeFiltersCountSuffix: String = "active filters",
    val customPatternsCountSuffix: String = "custom patterns",
    val customPatternHint: String = "e.g. adserver.com",
    val noCustomPatterns: String = "No custom patterns added yet.",
    val directUrlPlaceholder: String = "https://.../playlist.m3u8 or .mp4 / .mp3",
    val helpStep1: String = "1. Press Play inside the In-App Browser: Many websites only load the .m3u8, .mp4, or .mp3 stream URL after you tap Play on the video or track.",
    val helpStep2: String = "2. DRM-Protected Streaming Services: Paid platforms such as Netflix, Kinopoisk HD, Ivi, Okko, Wink, Megogo, and Spotify often encrypt streams with Widevine/CENC DRM. DRM-protected streams cannot be decrypted or saved offline, while non-DRM trailers, open streams, podcasts, and direct links download normally.",
    val helpStep3: String = "3. Expired Token Links: If an .m3u8 link expired, re-open the webpage in the browser extractor to capture a fresh stream link.",
    val batteryDialogTitle: String = "Background Downloads & Battery",
    val batteryDialogBody: String = "Android may throttle background network connections when battery optimization is strict. You can exempt Video Downloader in system battery settings for uninterrupted large downloads.",
    val openBatterySettings: String = "Open Battery Settings",
    val playerInvalidFilePrefix: String = "Playback error",
    val playerCorruptFile: String = "The file is corrupted or incomplete",
    val playerFileNotFound: String = "Media file path not found",
    val playerUnableToOpen: String = "Unable to open media file",
    val playerDeleteAndRedownloadHint: String = "This file is damaged or uses an unsupported format. Delete it and re-download the video.",
    val back: String = "Back",
    val reload: String = "Reload",
    val moreOptions: String = "More options",
    val refreshLibrary: String = "Refresh library",
    val clearUrl: String = "Clear URL",
    val pasteUrl: String = "Paste URL",
    val addPattern: String = "Add pattern",
    val deleteRule: String = "Delete rule",
    val playbackBack10s: String = "Back 10s",
    val playbackForward10s: String = "Forward 10s",
    val sdFallbackSavedToPhone: String = "SD card corrupted or rejected this file; saved safely to Phone storage instead.",
    val storagePhoneLabel: String = "Phone",
    val storageSdLabel: String = "SD / USB",
    val sdPermissionMissingHint: String = "SD / USB permission expired — tap Change to re-select folder",
    val adBlockerTitle: String = "Website Ad Blocker",
    val adBlockerSubtitle: String = "Block banners, popups, and ad trackers while browsing",
    val adBlockerOnStatus: String = "Ad blocker: ON",
    val adBlockerOffStatus: String = "Ad blocker: OFF",
    val forward: String = "Forward",
    val adBlockChipOn: String = "AdBlock ON",
    val adBlockChipOff: String = "AdBlock OFF",
    val webpageOrSearchHint: String = "URL or search site/movie (e.g. viju)",
    val searchOnGoogle: String = "Search on Google",
    val openWithExternalPlayer: String = "Open in external player",
    val over4GbQualityWarning: String = "> 4 GB • May not play in some players or copy to FAT32 USB/SD (720p recommended)"
) {
    fun describeHeight(height: Int): String {
        return when {
            height >= 2160 -> "$qualityBest (4K / $height)"
            height >= 1080 -> "$qualityBest ($height)"
            height >= 720 -> "$qualityHigh ($height)"
            height >= 480 -> "$qualityGood ($height)"
            height >= 360 -> "$qualityNormal ($height)"
            height >= 300 -> "$qualityMedium ($height)"
            height > 0 -> "$qualityLow ($height)"
            else -> qualityOriginal
        }
    }

    fun describeShortTier(height: Int): String {
        return when {
            height >= 1080 -> qualityBest
            height >= 720 -> qualityHigh
            height >= 480 -> qualityGood
            height >= 360 -> qualityNormal
            height >= 300 -> qualityMedium
            height > 0 -> qualityLow
            else -> ""
        }
    }

    fun describeAudioBitrate(kbps: Int): String {
        return when {
            kbps >= 300 -> "$qualityBest (${kbps} kbps)"
            kbps >= 240 -> "$qualityHigh (${kbps} kbps)"
            kbps >= 180 -> "$qualityGood (${kbps} kbps)"
            kbps >= 128 -> "$qualityNormal (${kbps} kbps)"
            kbps > 0 -> "$qualityLow (${kbps} kbps)"
            else -> formatAudioMp3
        }
    }

    fun describeShortAudioTier(kbps: Int): String {
        return when {
            kbps >= 300 -> qualityBest
            kbps >= 240 -> qualityHigh
            kbps >= 180 -> qualityGood
            kbps >= 128 -> qualityNormal
            kbps > 0 -> qualityLow
            else -> ""
        }
    }
}

val LocalAppStrings = staticCompositionLocalOf { AppStrings() }

object StringsProvider {
    fun resolve(languageCode: String): AppStrings {
        val effectiveCode = effectiveLanguageCode(languageCode)

        return when {
            effectiveCode.startsWith("ro") -> romanianStrings
            effectiveCode.startsWith("ru") -> russianStrings
            effectiveCode.startsWith("uk") -> ukrainianStrings
            effectiveCode.startsWith("es") -> spanishStrings
            effectiveCode.startsWith("fr") -> frenchStrings
            effectiveCode.startsWith("de") -> germanStrings
            effectiveCode.startsWith("it") -> italianStrings
            effectiveCode.startsWith("pt") -> portugueseStrings
            effectiveCode.startsWith("pl") -> polishStrings
            effectiveCode.startsWith("tr") -> turkishStrings
            effectiveCode.startsWith("bg") -> bulgarianStrings
            effectiveCode.startsWith("hu") -> hungarianStrings
            effectiveCode.startsWith("cs") -> czechStrings
            effectiveCode.startsWith("nl") -> dutchStrings
            effectiveCode.startsWith("el") -> greekStrings
            effectiveCode.startsWith("ar") -> arabicStrings
            effectiveCode.startsWith("hi") -> hindiStrings
            effectiveCode.startsWith("zh-tw") -> chineseTraditionalStrings
            effectiveCode.startsWith("zh") -> chineseStrings
            effectiveCode.startsWith("ja") -> japaneseStrings
            effectiveCode.startsWith("ko") -> koreanStrings
            else -> AppStrings()
        }
    }

    private val systemBootLanguage: String by lazy {
        Locale.getDefault().language.lowercase().ifBlank { "en" }
    }

    fun effectiveLanguageCode(languageCode: String): String {
        return if (languageCode == AppLanguage.SYSTEM.code) {
            systemBootLanguage
        } else {
            languageCode
        }.lowercase()
    }

    private val romanianStrings = AppStrings(
        tabTask = "Sarcină",
        tabDownload = "Descărcări",
        tabLibrary = "Bibliotecă",
        subtabWebpage = "URL Pagină",
        subtabStreamLink = "Link Stream",
        formatVideoMp4 = "Video (MP4)",
        formatAudioMp3 = "Audio (MP3)",
        filenameHint = "Nume fișier personalizat (opțional)",
        btnOpenExtract = "Deschide pagina și Extrage",
        btnStartDownload = "Începe descărcarea",
        videoPlatformsTitle = "Platforme Video (MP4)",
        audioPlatformsTitle = "Platforme Audio (MP3 / M4A)",
        whyDownloadFailed = "De ce a eșuat descărcarea?",
        saveToLabel = "Salvare în:",
        availableSpaceLabel = "Spațiu disponibil:",
        downloadWarning = "Sfat: Păstrați notificarea activă sau dezactivați optimizarea bateriei pentru descărcări lungi fără întreruperi.",
        downloadList = "Lista de descărcări",
        pauseAll = "Pauză totală",
        resumeAll = "Reluare totală",
        pause = "Pauză",
        resume = "Reia",
        retry = "Reîncearcă",
        cancel = "Anulează",
        noActiveDownloads = "Nicio descărcare activă",
        noActiveDownloadsDesc = "Deschideți o pagină web sau lipiți un link MP4, M3U8 sau MPD în fila Sarcină.",
        allFilter = "Toate",
        noLibraryFiles = "Niciun videoclip descărcat încă",
        noLibraryFilesDesc = "Videoclipurile MP4 finalizate vor apărea aici.",
        play = "Redă",
        share = "Distribuie",
        delete = "Șterge",
        settingsTitle = "Setări",
        sectionGeneral = "General",
        languageTitle = "Limbă",
        selectLanguage = "Selectați limba",
        searchLanguageHint = "Caută limba...",
        sectionDownload = "Descărcare",
        saveDirectory = "Director de salvare",
        chooseCustomFolderSd = "Alege cartelă SD / SSD USB…",
        sdCardDefaultName = "SD / USB",
        changeFolderShort = "Schimbă",
        autoCloseTitle = "Închide automat pagina la detectarea media",
        autoCloseSubtitle = "Dacă este dezactivat, browserul rămâne deschis pentru a alege alte fluxuri",
        maxConnectionsTitle = "Conexiuni maxime de descărcare",
        soundNotifyTitle = "Notificare sonoră",
        soundNotifySubtitle = "Sunet la finalizarea descărcării sau la eroare",
        vibrateNotifyTitle = "Notificare prin vibrație",
        vibrateNotifySubtitle = "Vibrație la finalizarea descărcării sau la eroare",
        sectionIgnoreUrls = "Listă URL ignorate (reclame etc.)",
        predefinedIgnoreTitle = "Linkuri ignorate predefinite",
        customIgnoreTitle = "Linkuri ignorate personalizate",
        sectionSupport = "Sistem și Suport",
        batteryOptTitle = "Optimizare baterie",
        batteryOptSubtitle = "Permite descărcări în fundal fără întreruperi",
        emailTitle = "Email",
        emailSubtitle = "Trimiteți feedback sau raportați o problemă cu un site",
        close = "Închide",
        save = "Salvează",
        done = "Gata",
        gotIt = "Am înțeles",
        playMediaPrompt = "Redați videoclipul pe pagină pentru a capta fluxul…",
        detectedStreams = "Fluxuri media detectate",
        statusQueued = "În coadă...",
        statusExtracting = "Se analizează fluxul...",
        statusMuxingAudio = "Se extrage audio...",
        statusMuxingVideo = "Se îmbină MP4...",
        statusPaused = "În pauză",
        statusFailed = "Eșuat",
        statusDownloadingVideo = "Se descarcă video",
        statusDownloadingAudio = "Se descarcă audio",
        selectQuality = "Alege calitatea",
        checkingQualities = "Se verifică calitățile disponibile…",
        qualityBest = "Cea mai bună",
        qualityHigh = "Înaltă",
        qualityGood = "Bună",
        qualityNormal = "Obișnuită",
        qualityMedium = "Medie",
        qualityLow = "Joasă",
        qualityOriginal = "Calitate originală",
        downloadNow = "Descarcă",
        probingQuality = "Se verifică calitatea…",
        desktopMode = "Mod Desktop",
        mobileMode = "Mod Mobil",
        pageLoadFailedTitle = "Pagina nu s-a putut încărca",
        blankPageHint = "Pagina pare goală sau blocată pe mobil.",
        tryDesktopMode = "Încearcă Mod Desktop",
        clearCacheReload = "Șterge cache și reîncarcă",
        openInBrowser = "Deschide în browser",
        audioLanguageLabel = "Limbă audio",
        audioLanguagesShort = "limbi audio",
        remainingTimeLabel = "Rămas:",
        downloadedLabel = "Descărcat:",
        segmentsLabel = "segmente",
        drmProtectedHint = "Protejat DRM",
        drmProtectedToast = "Acest flux este protejat cu DRM (Widevine) și nu poate fi descărcat.",
        systemDefaultLabel = "Implicit sistem",
        activeFiltersCountSuffix = "filtre active",
        customPatternsCountSuffix = "șabloane personalizate",
        customPatternHint = "ex. adserver.com",
        noCustomPatterns = "Nu există șabloane personalizate adăugate.",
        directUrlPlaceholder = "https://.../playlist.m3u8 sau .mp4 / .mp3",
        helpStep1 = "1. Apăsați Redare (Play) în browserul integrat: Multe site-uri încarcă fluxul .m3u8, .mp4 sau .mp3 abia după ce porniți redarea video sau audio.",
        helpStep2 = "2. Servicii cu protecție DRM: Platformele cu plată precum Netflix, Kinopoisk HD, Ivi, Okko, Wink, Megogo și Spotify criptează fluxurile cu Widevine/CENC DRM. Fluxurile protejate DRM nu pot fi decriptate sau salvate offline, în timp ce trailerele, fluxurile deschise și linkurile directe fără DRM se descarcă normal.",
        helpStep3 = "3. Linkuri cu token expirat: Dacă un link .m3u8 a expirat, redeschideți pagina în browser pentru a capta un link nou.",
        batteryDialogTitle = "Descărcări în fundal și baterie",
        batteryDialogBody = "Android poate limita conexiunile în fundal când optimizarea bateriei este strictă. Puteți exclude Video Downloader în setările bateriei pentru descărcări mari fără întreruperi.",
        openBatterySettings = "Deschide setările bateriei",
        playerInvalidFilePrefix = "Eroare de redare",
        playerCorruptFile = "Fișierul este corupt sau incomplet",
        playerFileNotFound = "Calea fișierului media nu a fost găsită",
        playerUnableToOpen = "Nu se poate deschide fișierul media",
        playerDeleteAndRedownloadHint = "Acest fișier este deteriorat sau are un format incompatibil. Ștergeți-l și descărcați-l din nou.",
        back = "Înapoi",
        reload = "Reîncarcă",
        moreOptions = "Mai multe opțiuni",
        refreshLibrary = "Actualizează biblioteca",
        clearUrl = "Șterge URL",
        pasteUrl = "Lipește URL",
        addPattern = "Adaugă șablon",
        deleteRule = "Șterge regula",
        playbackBack10s = "Înapoi 10s",
        playbackForward10s = "Înainte 10s",
        sdFallbackSavedToPhone = "Cardul micro SD a corupt sau refuzat fișierul; videoclipul a fost salvat în siguranță în memoria telefonului.",
        storagePhoneLabel = "Telefon",
        storageSdLabel = "SD / USB",
        sdPermissionMissingHint = "Permisiunea SD / USB a expirat — apasă Schimbă și alege din nou folderul",
        adBlockerTitle = "Blocare reclame pe site-uri",
        adBlockerSubtitle = "Blochează reclamele, ferestrele pop-up și trackerele în browser",
        adBlockerOnStatus = "Blocare reclame: PORNIT",
        adBlockerOffStatus = "Blocare reclame: OPRIT",
        forward = "Înainte",
        adBlockChipOn = "AdBlock PORNIT",
        adBlockChipOff = "AdBlock OPRIT",
        webpageOrSearchHint = "URL sau caută site/film (ex. viju)",
        searchOnGoogle = "Caută pe Google",
        openWithExternalPlayer = "Deschide cu alt player",
        over4GbQualityWarning = "> 4 GB • Unele playere sau USB/SD FAT32 nu îl citesc (recomandat 720p)"
    )

    private val russianStrings = AppStrings(
        tabTask = "Задача",
        tabDownload = "Загрузки",
        tabLibrary = "Медиа",
        subtabWebpage = "URL страницы",
        subtabStreamLink = "Ссылка потока",
        formatVideoMp4 = "Видео (MP4)",
        formatAudioMp3 = "Аудио (MP3)",
        filenameHint = "Имя файла (необязательно)",
        btnOpenExtract = "Открыть и извлечь медиа",
        btnStartDownload = "Начать загрузку",
        videoPlatformsTitle = "Видео платформы (MP4)",
        audioPlatformsTitle = "Аудио платформы (MP3 / M4A)",
        whyDownloadFailed = "Почему загрузка не удалась?",
        saveToLabel = "Сохранить в:",
        availableSpaceLabel = "Свободно:",
        downloadWarning = "Совет: не отключайте уведомление и разрешите работу в фоне для стабильной загрузки.",
        downloadList = "Список загрузок",
        pauseAll = "Пауза все",
        resumeAll = "Продолжить все",
        pause = "Пауза",
        resume = "Продолжить",
        retry = "Повтор",
        cancel = "Отмена",
        noActiveDownloads = "Нет активных загрузок",
        noActiveDownloadsDesc = "Откройте сайт или вставьте ссылку MP4, M3U8 или MPD во вкладке Задача.",
        allFilter = "Все",
        noLibraryFiles = "Нет загруженных видео",
        noLibraryFilesDesc = "Готовые видео MP4 появятся здесь.",
        play = "Воспроизвести",
        share = "Поделиться",
        delete = "Удалить",
        settingsTitle = "Настройки",
        sectionGeneral = "Основные",
        languageTitle = "Язык",
        selectLanguage = "Выберите язык",
        searchLanguageHint = "Поиск языка...",
        sectionDownload = "Загрузка",
        saveDirectory = "Папка сохранения",
        chooseCustomFolderSd = "Выбрать SD-карту / USB SSD…",
        sdCardDefaultName = "SD / USB",
        changeFolderShort = "Изменить",
        autoCloseTitle = "Автозакрытие страницы при обнаружении медиа",
        autoCloseSubtitle = "Если выключено, браузер останется открытым для выбора других потоков",
        maxConnectionsTitle = "Макс. число потоков",
        soundNotifyTitle = "Звуковое уведомление",
        soundNotifySubtitle = "Звук при завершении загрузки или ошибке",
        vibrateNotifyTitle = "Вибрация",
        vibrateNotifySubtitle = "Вибрация при завершении загрузки или ошибке",
        sectionIgnoreUrls = "Игнорируемые URL (реклама и т.д.)",
        predefinedIgnoreTitle = "Встроенные фильтры",
        customIgnoreTitle = "Пользовательские фильтры",
        sectionSupport = "Система и поддержка",
        batteryOptTitle = "Оптимизация батареи",
        batteryOptSubtitle = "Разрешить фоновую загрузку без ограничений",
        emailTitle = "Email",
        emailSubtitle = "Отправить отзыв или сообщить о проблеме",
        close = "Закрыть",
        save = "Сохранить",
        done = "Готово",
        gotIt = "Понятно",
        playMediaPrompt = "Включите видео на странице для перехвата потока…",
        detectedStreams = "Найденные потоки",
        statusQueued = "В очереди...",
        statusExtracting = "Анализ потока...",
        statusMuxingAudio = "Извлечение аудио...",
        statusMuxingVideo = "Сборка MP4...",
        statusPaused = "Пауза",
        statusFailed = "Ошибка",
        statusDownloadingVideo = "Загрузка видео",
        statusDownloadingAudio = "Загрузка аудио",
        selectQuality = "Выберите качество",
        checkingQualities = "Проверка доступного качества…",
        qualityBest = "Наилучшее",
        qualityHigh = "Высокое",
        qualityGood = "Хорошее",
        qualityNormal = "Обычное",
        qualityMedium = "Среднее",
        qualityLow = "Низкое",
        qualityOriginal = "Оригинальное качество",
        downloadNow = "Скачать",
        probingQuality = "Проверка качества…",
        desktopMode = "ПК-версия",
        mobileMode = "Мобильная версия",
        pageLoadFailedTitle = "Не удалось загрузить страницу",
        blankPageHint = "Страница пуста или заблокирована в мобильной версии.",
        tryDesktopMode = "Открыть ПК-версию",
        clearCacheReload = "Очистить кэш и обновить",
        openInBrowser = "Открыть в браузере",
        audioLanguageLabel = "Язык аудио",
        audioLanguagesShort = "язык(а) аудио",
        remainingTimeLabel = "Осталось:",
        downloadedLabel = "Загружено:",
        segmentsLabel = "сегментов",
        drmProtectedHint = "Защита DRM",
        drmProtectedToast = "Этот поток защищён аппаратным DRM (Widevine) и не может быть скачан.",
        systemDefaultLabel = "Как в системе",
        activeFiltersCountSuffix = "активных фильтров",
        customPatternsCountSuffix = "своих шаблонов",
        customPatternHint = "напр. adserver.com",
        noCustomPatterns = "Пользовательские шаблоны ещё не добавлены.",
        directUrlPlaceholder = "https://.../playlist.m3u8 или .mp4 / .mp3",
        helpStep1 = "1. Нажмите «Воспроизвести» во встроенном браузере: многие сайты загружают ссылку .m3u8, .mp4 или .mp3 только после запуска видео или трека.",
        helpStep2 = "2. Сервисы с защитой DRM: платные платформы вроде Netflix, Кинопоиск HD, Ivi, Okko, Wink, Megogo и Spotify шифруют потоки с помощью Widevine/CENC DRM. Защищённые DRM потоки невозможно расшифровать и сохранить, тогда как открытые потоки, трейлеры и прямые ссылки без DRM скачиваются без проблем.",
        helpStep3 = "3. Устаревшая ссылка с токеном: если срок действия .m3u8 истёк, снова откройте страницу во встроенном браузере, чтобы перехватить свежую ссылку.",
        batteryDialogTitle = "Фоновая загрузка и батарея",
        batteryDialogBody = "Android может ограничивать сетевую активность в фоне при строгой оптимизации батареи. Добавьте Video Downloader в исключения настроек батареи для стабильной загрузки больших файлов.",
        openBatterySettings = "Настройки батареи",
        playerInvalidFilePrefix = "Ошибка воспроизведения",
        playerCorruptFile = "Файл повреждён или загружен не полностью",
        playerFileNotFound = "Путь к медиафайлу не найден",
        playerUnableToOpen = "Не удалось открыть медиафайл",
        playerDeleteAndRedownloadHint = "Этот файл повреждён или имеет неподдерживаемый формат. Удалите его и скачайте заново.",
        back = "Назад",
        reload = "Обновить",
        moreOptions = "Дополнительно",
        refreshLibrary = "Обновить медиатеку",
        clearUrl = "Очистить URL",
        pasteUrl = "Вставить URL",
        addPattern = "Добавить шаблон",
        deleteRule = "Удалить правило",
        playbackBack10s = "Назад на 10с",
        playbackForward10s = "Вперёд на 10с",
        sdFallbackSavedToPhone = "SD-карта повредила или отклонила файл; видео безопасно сохранено в память телефона.",
        storagePhoneLabel = "Телефон",
        storageSdLabel = "SD / USB",
        sdPermissionMissingHint = "Доступ к SD / USB утрачен — нажмите Изменить и выберите папку снова",
        adBlockerTitle = "Блокировка рекламы на сайтах",
        adBlockerSubtitle = "Блокировать баннеры, всплывающие окна и трекеры в браузере",
        adBlockerOnStatus = "Блокировка рекламы: ВКЛ",
        adBlockerOffStatus = "Блокировка рекламы: ВЫКЛ",
        forward = "Вперёд",
        adBlockChipOn = "AdBlock ВКЛ",
        adBlockChipOff = "AdBlock ВЫКЛ",
        webpageOrSearchHint = "URL или поиск сайта/фильма (напр. viju)",
        searchOnGoogle = "Найти в Google",
        openWithExternalPlayer = "Открыть в другом плеере",
        over4GbQualityWarning = "> 4 ГБ • Может не открыться в некоторых плеерах или на FAT32 (лучше 720p)"
    )

    private val ukrainianStrings = AppStrings(
        tabTask = "Завдання",
        tabDownload = "Завантаження",
        tabLibrary = "Медіа",
        subtabWebpage = "URL сторінки",
        subtabStreamLink = "Посилання потоку",
        formatVideoMp4 = "Відео (MP4)",
        formatAudioMp3 = "Аудіо (MP3)",
        filenameHint = "Назва файлу (необов'язково)",
        btnOpenExtract = "Відкрити та витягти медіа",
        btnStartDownload = "Почати завантаження",
        whyDownloadFailed = "Чому завантаження не вдалося?",
        saveToLabel = "Зберегти в:",
        availableSpaceLabel = "Вільно:",
        downloadList = "Список завантажень",
        pauseAll = "Пауза все",
        resumeAll = "Продовжити все",
        pause = "Пауза",
        resume = "Продовжити",
        retry = "Повтор",
        cancel = "Скасувати",
        settingsTitle = "Налаштування",
        sectionGeneral = "Загальні",
        languageTitle = "Мова",
        selectLanguage = "Оберіть мову",
        searchLanguageHint = "Пошук мови...",
        sectionDownload = "Завантаження",
        saveDirectory = "Папка збереження",
        chooseCustomFolderSd = "Обрати SD-карту / USB SSD…",
        sdCardDefaultName = "SD / USB",
        changeFolderShort = "Змінити",
        close = "Закрити",
        save = "Зберегти",
        done = "Готово",
        gotIt = "Зрозуміло",
        audioLanguageLabel = "Мова аудіо",
        audioLanguagesShort = "мови аудіо",
        remainingTimeLabel = "Залишилось:",
        downloadedLabel = "Завантажено:",
        segmentsLabel = "сегментів",
        forward = "Вперед",
        adBlockChipOn = "AdBlock УВІМК",
        adBlockChipOff = "AdBlock ВИМК",
        webpageOrSearchHint = "URL або пошук сайту/фільму",
        searchOnGoogle = "Шукати в Google",
        openWithExternalPlayer = "Відкрити в іншому плеєрі"
    )

    private val spanishStrings = AppStrings(
        tabTask = "Tarea",
        tabDownload = "Descargas",
        tabLibrary = "Biblioteca",
        subtabWebpage = "URL de página",
        subtabStreamLink = "Enlace directo",
        btnOpenExtract = "Abrir página y extraer",
        btnStartDownload = "Iniciar descarga",
        whyDownloadFailed = "¿Por qué falló la descarga?",
        saveToLabel = "Guardar en:",
        availableSpaceLabel = "Espacio disponible:",
        downloadList = "Lista de descargas",
        pauseAll = "Pausar todo",
        resumeAll = "Reanudar todo",
        pause = "Pausa",
        resume = "Reanudar",
        retry = "Reintentar",
        cancel = "Cancelar",
        allFilter = "Todo",
        play = "Reproducir",
        share = "Compartir",
        delete = "Eliminar",
        settingsTitle = "Ajustes",
        sectionGeneral = "General",
        languageTitle = "Idioma",
        selectLanguage = "Seleccionar idioma",
        searchLanguageHint = "Buscar idioma...",
        sectionDownload = "Descarga",
        saveDirectory = "Carpeta de guardado",
        close = "Cerrar",
        save = "Guardar",
        done = "Listo",
        gotIt = "Entendido"
    )

    private val frenchStrings = AppStrings(
        tabTask = "Tâche",
        tabDownload = "Téléchargements",
        tabLibrary = "Bibliothèque",
        subtabWebpage = "URL de la page",
        subtabStreamLink = "Lien direct",
        btnOpenExtract = "Ouvrir et extraire",
        btnStartDownload = "Démarrer",
        whyDownloadFailed = "Pourquoi le téléchargement a échoué ?",
        saveToLabel = "Enregistrer dans :",
        availableSpaceLabel = "Espace disponible :",
        downloadList = "File de téléchargement",
        pauseAll = "Tout suspendre",
        resumeAll = "Tout reprendre",
        pause = "Pause",
        resume = "Reprendre",
        retry = "Réessayer",
        cancel = "Annuler",
        allFilter = "Tout",
        play = "Lire",
        share = "Partager",
        delete = "Supprimer",
        settingsTitle = "Paramètres",
        sectionGeneral = "Général",
        languageTitle = "Langue",
        selectLanguage = "Choisir la langue",
        searchLanguageHint = "Rechercher une langue...",
        sectionDownload = "Téléchargement",
        saveDirectory = "Dossier de destination",
        close = "Fermer",
        save = "Enregistrer",
        done = "Terminé",
        gotIt = "Compris"
    )

    private val germanStrings = AppStrings(
        tabTask = "Aufgabe",
        tabDownload = "Downloads",
        tabLibrary = "Mediathek",
        subtabWebpage = "Webseiten-URL",
        subtabStreamLink = "Stream-Link",
        btnOpenExtract = "Seite öffnen & extrahieren",
        btnStartDownload = "Download starten",
        whyDownloadFailed = "Warum ist der Download fehlgeschlagen?",
        saveToLabel = "Speichern unter:",
        availableSpaceLabel = "Verfügbarer Speicher:",
        downloadList = "Download-Liste",
        pauseAll = "Alle pausieren",
        resumeAll = "Alle fortsetzen",
        pause = "Pause",
        resume = "Fortsetzen",
        retry = "Erneut",
        cancel = "Abbrechen",
        allFilter = "Alle",
        play = "Abspielen",
        share = "Teilen",
        delete = "Löschen",
        settingsTitle = "Einstellungen",
        sectionGeneral = "Allgemein",
        languageTitle = "Sprache",
        selectLanguage = "Sprache wählen",
        searchLanguageHint = "Sprache suchen...",
        sectionDownload = "Download",
        saveDirectory = "Speicherordner",
        close = "Schließen",
        save = "Speichern",
        done = "Fertig",
        gotIt = "Verstanden"
    )

    private val italianStrings = AppStrings(
        tabTask = "Attività",
        tabDownload = "Download",
        tabLibrary = "Libreria",
        subtabWebpage = "URL pagina",
        subtabStreamLink = "Link stream",
        btnOpenExtract = "Apri pagina ed estrai",
        btnStartDownload = "Avvia download",
        whyDownloadFailed = "Perché il download è fallito?",
        saveToLabel = "Salva in:",
        availableSpaceLabel = "Spazio disponibile:",
        downloadList = "Elenco download",
        pauseAll = "Metti in pausa tutto",
        resumeAll = "Riprendi tutto",
        pause = "Pausa",
        resume = "Riprendi",
        retry = "Riprova",
        cancel = "Annulla",
        allFilter = "Tutto",
        play = "Riproduci",
        share = "Condividi",
        delete = "Elimina",
        settingsTitle = "Impostazioni",
        sectionGeneral = "Generale",
        languageTitle = "Lingua",
        selectLanguage = "Seleziona lingua",
        searchLanguageHint = "Cerca lingua...",
        sectionDownload = "Download",
        saveDirectory = "Cartella di salvataggio",
        close = "Chiudi",
        save = "Salva",
        done = "Fatto",
        gotIt = "Ho capito"
    )

    private val portugueseStrings = AppStrings(
        tabTask = "Tarefa",
        tabDownload = "Downloads",
        tabLibrary = "Biblioteca",
        subtabWebpage = "URL da página",
        subtabStreamLink = "Link direto",
        btnOpenExtract = "Abrir página e extrair",
        btnStartDownload = "Iniciar download",
        whyDownloadFailed = "Por que o download falhou?",
        saveToLabel = "Salvar em:",
        availableSpaceLabel = "Espaço disponível:",
        downloadList = "Lista de downloads",
        pauseAll = "Pausar tudo",
        resumeAll = "Retomar tudo",
        pause = "Pausar",
        resume = "Retomar",
        retry = "Tentar novamente",
        cancel = "Cancelar",
        allFilter = "Tudo",
        play = "Reproduzir",
        share = "Compartilhar",
        delete = "Excluir",
        settingsTitle = "Configurações",
        sectionGeneral = "Geral",
        languageTitle = "Idioma",
        selectLanguage = "Selecionar idioma",
        searchLanguageHint = "Pesquisar idioma...",
        sectionDownload = "Download",
        saveDirectory = "Pasta de salvamento",
        close = "Fechar",
        save = "Salvar",
        done = "Concluído",
        gotIt = "Entendi"
    )

    private val polishStrings = AppStrings(
        tabTask = "Zadanie",
        tabDownload = "Pobieranie",
        tabLibrary = "Biblioteka",
        btnOpenExtract = "Otwórz stronę i wyodrębnij",
        btnStartDownload = "Rozpocznij pobieranie",
        settingsTitle = "Ustawienia",
        sectionGeneral = "Ogólne",
        languageTitle = "Język",
        selectLanguage = "Wybierz język",
        searchLanguageHint = "Szukaj języka...",
        close = "Zamknij",
        save = "Zapisz",
        done = "Gotowe"
    )

    private val turkishStrings = AppStrings(
        tabTask = "Görev",
        tabDownload = "İndirilenler",
        tabLibrary = "Kitaplık",
        btnOpenExtract = "Sayfayı aç ve çıkar",
        btnStartDownload = "İndirmeyi Başlat",
        settingsTitle = "Ayarlar",
        sectionGeneral = "Genel",
        languageTitle = "Dil",
        selectLanguage = "Dil seçin",
        searchLanguageHint = "Dil ara...",
        close = "Kapat",
        save = "Kaydet",
        done = "Tamam"
    )

    private val bulgarianStrings = AppStrings(
        tabTask = "Задача",
        tabDownload = "Изтегляния",
        tabLibrary = "Библиотека",
        settingsTitle = "Настройки",
        sectionGeneral = "Общи",
        languageTitle = "Език",
        selectLanguage = "Изберете език",
        searchLanguageHint = "Търсене на език..."
    )

    private val hungarianStrings = AppStrings(
        tabTask = "Feladat",
        tabDownload = "Letöltések",
        tabLibrary = "Könyvtár",
        settingsTitle = "Beállítások",
        sectionGeneral = "Általános",
        languageTitle = "Nyelv",
        selectLanguage = "Nyelv kiválasztása",
        searchLanguageHint = "Nyelv keresése..."
    )

    private val czechStrings = AppStrings(
        tabTask = "Úkol",
        tabDownload = "Stahování",
        tabLibrary = "Knihovna",
        settingsTitle = "Nastavení",
        sectionGeneral = "Obecné",
        languageTitle = "Jazyk",
        selectLanguage = "Vyberte jazyk",
        searchLanguageHint = "Hledat jazyk..."
    )

    private val dutchStrings = AppStrings(
        tabTask = "Taak",
        tabDownload = "Downloads",
        tabLibrary = "Bibliotheek",
        settingsTitle = "Instellingen",
        sectionGeneral = "Algemeen",
        languageTitle = "Taal",
        selectLanguage = "Selecteer taal",
        searchLanguageHint = "Zoek taal..."
    )

    private val greekStrings = AppStrings(
        tabTask = "Εργασία",
        tabDownload = "Λήψεις",
        tabLibrary = "Βιβλιοθήκη",
        settingsTitle = "Ρυθμίσεις",
        sectionGeneral = "Γενικά",
        languageTitle = "Γλώσσα",
        selectLanguage = "Επιλέξτε γλώσσα",
        searchLanguageHint = "Αναζήτηση γλώσσας..."
    )

    private val arabicStrings = AppStrings(
        tabTask = "مهمة",
        tabDownload = "التنزيلات",
        tabLibrary = "المكتبة",
        btnOpenExtract = "فتح الصفحة واستخراج الوسائط",
        btnStartDownload = "بدء التنزيل",
        settingsTitle = "الإعدادات",
        sectionGeneral = "عام",
        languageTitle = "اللغة",
        selectLanguage = "اختر اللغة",
        searchLanguageHint = "ابحث عن اللغة...",
        close = "إغلاق",
        save = "حفظ",
        done = "تم"
    )

    private val hindiStrings = AppStrings(
        tabTask = "टास्क",
        tabDownload = "डाउनलोड",
        tabLibrary = "लाइब्रेरी",
        settingsTitle = "सेटिंग्स",
        sectionGeneral = "सामान्य",
        languageTitle = "भाषा",
        selectLanguage = "भाषा चुनें",
        searchLanguageHint = "भाषा खोजें..."
    )

    private val chineseStrings = AppStrings(
        tabTask = "任务",
        tabDownload = "下载",
        tabLibrary = "媒体库",
        btnOpenExtract = "打开网页并提取媒体",
        btnStartDownload = "开始下载",
        settingsTitle = "设置",
        sectionGeneral = "通用",
        languageTitle = "语言",
        selectLanguage = "选择语言",
        searchLanguageHint = "搜索语言...",
        close = "关闭",
        save = "保存",
        done = "完成"
    )

    private val chineseTraditionalStrings = AppStrings(
        tabTask = "任務",
        tabDownload = "下載",
        tabLibrary = "媒體庫",
        btnOpenExtract = "開啟網頁並擷取媒體",
        btnStartDownload = "開始下載",
        settingsTitle = "設定",
        sectionGeneral = "一般",
        languageTitle = "語言",
        selectLanguage = "選擇語言",
        searchLanguageHint = "搜尋語言...",
        close = "關閉",
        save = "儲存",
        done = "完成"
    )

    private val japaneseStrings = AppStrings(
        tabTask = "タスク",
        tabDownload = "ダウンロード",
        tabLibrary = "ライブラリ",
        btnOpenExtract = "ページを開いて抽出",
        btnStartDownload = "ダウンロード開始",
        settingsTitle = "設定",
        sectionGeneral = "一般",
        languageTitle = "言語",
        selectLanguage = "言語を選択",
        searchLanguageHint = "言語を検索...",
        close = "閉じる",
        save = "保存",
        done = "完了"
    )

    private val koreanStrings = AppStrings(
        tabTask = "작업",
        tabDownload = "다운로드",
        tabLibrary = "보관함",
        btnOpenExtract = "페이지 열기 및 추출",
        btnStartDownload = "다운로드 시작",
        settingsTitle = "설정",
        sectionGeneral = "일반",
        languageTitle = "언어",
        selectLanguage = "언어 선택",
        searchLanguageHint = "언어 검색...",
        close = "닫기",
        save = "저장",
        done = "완료"
    )
}
