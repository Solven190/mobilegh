package com.mobilegh.i18n

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.InputStream
import java.util.Locale

/** 界面语言的选择：固定中文、英文、阿拉伯语，或跟随系统（中文系统用中文，阿拉伯语系统用阿拉伯语，其余用英文） */
enum class AppLanguage(val code: String) {
    Chinese("zh"), English("en"), Arabic("ar"), System("system");

    companion object {
        fun of(code: String?): AppLanguage = entries.firstOrNull { it.code == code } ?: Chinese
    }
}

/**
 * 界面文案的中文、英文与阿拉伯语切换。
 *
 * 源码里的文案本身就是中文，同时是词典的键：中文模式原样返回，英文和阿拉伯语模式分别去
 * `assets/i18n/en.tsv`、`assets/i18n/ar.tsv` 查对应译文，查不到就退回中文（宁可显示中文也不显示空白或键名）。
 * 带变量的文案用 `{0}`、`{1}` 占位（[trf]），译文必须保留同样的占位符。
 *
 * 当前语言是 Compose 状态：界面读取文案时自动订阅，切换后立即重组刷新。
 * 界面方向只由最终语言决定（阿拉伯语从右到左，其余从左到右），不由设备语言决定。
 */
object I18n {
    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null

    @Volatile private var dictionaries: Map<AppLanguage, Map<String, String>> = emptyMap()

    var choice by mutableStateOf(AppLanguage.Chinese)
        private set

    /** 选择最终落到的语言，永远不是 [AppLanguage.System] */
    var language by mutableStateOf(AppLanguage.Chinese)
        private set

    val isEnglish: Boolean get() = language == AppLanguage.English

    val isArabic: Boolean get() = language == AppLanguage.Arabic

    /** 阿拉伯语界面从右到左，其余语言从左到右 */
    val isRtl: Boolean get() = isArabic

    /** 当前语言的代码（zh / en / ar），供翻译目标语言等处使用 */
    val languageCode: String get() = language.code

    /** 当前语言的 Locale；阿拉伯语固定使用西文数字，与 GitHub 的数字显示保持一致 */
    val locale: Locale
        get() = when (language) {
            AppLanguage.Arabic -> Locale.forLanguageTag("ar-u-nu-latn")
            AppLanguage.English -> Locale.ENGLISH
            else -> Locale.SIMPLIFIED_CHINESE
        }

    fun init(context: Context) {
        appContext = context.applicationContext
        prefs = appContext!!.getSharedPreferences("i18n", Context.MODE_PRIVATE)
        choice = AppLanguage.of(prefs!!.getString("lang", null))
        language = resolve(choice, Locale.getDefault().language)
    }

    fun select(language: AppLanguage) {
        prefs?.edit()?.putString("lang", language.code)?.apply()
        choice = language
        this.language = resolve(language, Locale.getDefault().language)
    }

    /** 当前选择最终落到的语言：跟随系统时中文用中文、阿拉伯语用阿拉伯语，其余用英文 */
    internal fun resolve(choice: AppLanguage, systemLanguage: String): AppLanguage = when (choice) {
        AppLanguage.System -> when {
            systemLanguage.equals("zh", ignoreCase = true) -> AppLanguage.Chinese
            systemLanguage.equals("ar", ignoreCase = true) -> AppLanguage.Arabic
            else -> AppLanguage.English
        }
        else -> choice
    }

    fun tr(zh: String): String {
        if (language == AppLanguage.Chinese) return zh
        return dictionary()[zh] ?: zh
    }

    fun trf(template: String, vararg args: Any?): String = fill(tr(template), args)

    /**
     * 同一个中文词在不同位置对应不同译法（「标签」既是 Issue 的 label 也是 git 的 tag）时带上语境：
     * 词典里先查「中文|语境」，没有再退回普通条目。中文模式下语境不显示。
     */
    fun trc(zh: String, context: String): String {
        if (language == AppLanguage.Chinese) return zh
        val dict = dictionary()
        return dict["$zh|$context"] ?: dict[zh] ?: zh
    }

    private fun dictionary(): Map<String, String> {
        val current = language
        dictionaries[current]?.let { return it }
        return synchronized(this) {
            dictionaries[current] ?: run {
                val loaded = runCatching {
                    appContext!!.assets.open("i18n/${current.code}.tsv").use { parseDictionary(it) }
                }.getOrDefault(emptyMap())
                dictionaries = dictionaries + (current to loaded)
                loaded
            }
        }
    }

    /** 词典格式：每行 `中文<TAB>译文`，换行、制表符、反斜杠分别写成 `\n`、`\t`、`\\`；以 `##` 开头的行是注释 */
    internal fun parseDictionary(input: InputStream): Map<String, String> =
        parseDictionary(input.bufferedReader(Charsets.UTF_8).readText())

    internal fun parseDictionary(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        text.lineSequence().forEach { line ->
            if (line.isEmpty() || line.startsWith("##")) return@forEach
            val tab = line.indexOf('\t')
            if (tab <= 0) return@forEach
            out[unescape(line.substring(0, tab))] = unescape(line.substring(tab + 1))
        }
        return out
    }

    internal fun escape(text: String): String =
        text.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t").replace("\r", "\\r")

    internal fun unescape(text: String): String {
        if ('\\' !in text) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '\\' -> sb.append('\\')
                    else -> sb.append(c).append(text[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /** 把 `{0}`、`{1}` 换成对应参数；超出范围的占位符原样保留 */
    internal fun fill(template: String, args: Array<out Any?>): String {
        if (args.isEmpty() || '{' !in template) return template
        val sb = StringBuilder(template.length + 16)
        var i = 0
        while (i < template.length) {
            val c = template[i]
            if (c == '{') {
                val close = template.indexOf('}', i + 1)
                val index = if (close > i + 1) template.substring(i + 1, close).toIntOrNull() else null
                if (index != null && index in args.indices) {
                    sb.append(args[index].toString())
                    i = close + 1
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }
}

/** 取当前语言的文案；参数是中文原文 */
fun tr(zh: String): String = I18n.tr(zh)

/** 取带语境的文案：同一个中文词在不同位置译法不同时使用，词典键是「中文|语境」 */
fun trc(zh: String, context: String): String = I18n.trc(zh, context)

/** 取带变量的文案：模板里用 `{0}`、`{1}` 占位 */
fun trf(template: String, vararg args: Any?): String = I18n.trf(template, *args)
