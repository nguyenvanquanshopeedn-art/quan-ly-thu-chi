package com.quanly.thuchi

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.abs

data class TransactionItem(
    val id: Long,
    val date: String,
    val isIncome: Boolean,
    val category: String,
    val amount: Long,
    val payment: String,
    val desc: String,
    val note: String
)

enum class NeedGroup(val viLabel: String, val enLabel: String) {
    ESSENTIAL("Thiết yếu", "Needs"),
    FLEXIBLE("Linh hoạt", "Wants");

    fun label(lang: String): String {
        return when (lang) {
            "vi" -> viLabel
            "ja" -> if (this == ESSENTIAL) "必要" else "自由"
            "ko" -> if (this == ESSENTIAL) "필수" else "선택"
            "zh" -> if (this == ESSENTIAL) "必需" else "非必需"
            else -> enLabel
        }
    }
}

enum class AppLangMode(val shortTag: String) {
    AUTO_DEVICE("Auto"),
    VI("VI"),
    EN("EN"),
    JA("JA"),
    KO("KO"),
    ZH("ZH")
}

private val SUPPORTED_LANGS = setOf("vi", "en", "ja", "ko", "zh")

data class MonthlySummary(
    val monthKey: String,
    val totalIncome: Long,
    val essentialExpense: Long,
    val flexibleExpense: Long
) {
    val totalExpense: Long get() = essentialExpense + flexibleExpense
    val balance: Long get() = totalIncome - totalExpense
}

object LocalVaultCrypto {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "quanly_thuchi_aes_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        return "$ivB64:$ctB64"
    }

    fun decrypt(payload: String): String {
        val parts = payload.split(":")
        require(parts.size == 2) { "Invalid encrypted payload" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val cipherText = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(GCM_TAG_BITS, iv)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), spec)
        return String(cipher.doFinal(cipherText), StandardCharsets.UTF_8)
    }
}

private const val STORAGE_FILE = "transactions_data.json"
private const val PREFS_NAME = "ql_thuchi_prefs"
private const val KEY_SHEET_ID = "google_sheet_id"
private const val KEY_LANG_MODE = "app_lang_mode"
private const val SHEETS_SCOPE = "https://www.googleapis.com/auth/spreadsheets"

// Thay 2 mã ID test dưới đây bằng Ad Unit ID thật từ AdMob khi phát hành
private const val AD_UNIT_APP_OPEN = "ca-app-pub-3940256099942544/9257395921"
private const val AD_UNIT_BANNER = "ca-app-pub-3940256099942544/6300978111"

private const val TAB_SUMMARY = 0
private const val TAB_INCOME = 1
private const val TAB_EXPENSE = 2
private const val TAB_SHEET = 3

private val EmeraldPrimary = Color(0xFF0D8A53)
private val EmeraldDark = Color(0xFF06683D)
private val ExpenseRed = Color(0xFFE11D48)
private val SheetBlue = Color(0xFF1D4ED8)
private val SlateDark = Color(0xFF0F172A)
private val SurfaceBg = Color(0xFFF4F7F6)

private val I18N_STRINGS: Map<String, Map<String, String>> = mapOf(
    "app_title" to mapOf(
        "vi" to "Quản Lý Thu Chi Hằng Ngày",
        "en" to "Daily Income & Expense",
        "ja" to "毎日の収支管理",
        "ko" to "일일 수입 및 지출 관리",
        "zh" to "每日收支记账"
    ),
    "encrypted_status" to mapOf(
        "vi" to "Mã hóa AES/GCM ($STORAGE_FILE)",
        "en" to "AES/GCM Encrypted ($STORAGE_FILE)",
        "ja" to "AES/GCM暗号化保存 ($STORAGE_FILE)",
        "ko" to "AES/GCM 암호화 저장 ($STORAGE_FILE)",
        "zh" to "AES/GCM 加密存储 ($STORAGE_FILE)"
    ),
    "tab_summary" to mapOf(
        "vi" to "Tổng hợp",
        "en" to "Summary",
        "ja" to "概要",
        "ko" to "요약",
        "zh" to "汇总"
    ),
    "tab_income" to mapOf(
        "vi" to "Thu",
        "en" to "In",
        "ja" to "収入",
        "ko" to "수입",
        "zh" to "收入"
    ),
    "tab_expense" to mapOf(
        "vi" to "Chi",
        "en" to "Out",
        "ja" to "支出",
        "ko" to "지출",
        "zh" to "支出"
    ),
    "all_months" to mapOf(
        "vi" to "Tất cả tháng",
        "en" to "All months",
        "ja" to "全期間",
        "ko" to "전체 월",
        "zh" to "全部月份"
    ),
    "current_balance" to mapOf(
        "vi" to "SỐ DƯ HIỆN TẠI",
        "en" to "CURRENT BALANCE",
        "ja" to "現在の残高",
        "ko" to "현재 잔액",
        "zh" to "当前结余"
    ),
    "total_income" to mapOf(
        "vi" to "TỔNG THU",
        "en" to "TOTAL INCOME",
        "ja" to "総収入",
        "ko" to "총 수입",
        "zh" to "总收入"
    ),
    "total_expense" to mapOf(
        "vi" to "TỔNG CHI",
        "en" to "TOTAL EXPENSE",
        "ja" to "総支出",
        "ko" to "총 지출",
        "zh" to "总支出"
    ),
    "needs_breakdown" to mapOf(
        "vi" to "Phân Bổ Chi Tiêu Theo Nhu Cầu",
        "en" to "Expense Breakdown by Needs",
        "ja" to "ニーズ別支出内訳",
        "ko" to "필요 항목별 지출 분석",
        "zh" to "按需求分类支出"
    ),
    "essential_bullet" to mapOf(
        "vi" to "• Nhu cầu thiết yếu:",
        "en" to "• Essential needs:",
        "ja" to "• 必要な支出:",
        "ko" to "• 필수 지출:",
        "zh" to "• 必需支出:"
    ),
    "flexible_bullet" to mapOf(
        "vi" to "• Chi tiêu linh hoạt:",
        "en" to "• Flexible wants:",
        "ja" to "• 自由な支出:",
        "ko" to "• 선택 지출:",
        "zh" to "• 非必需支出:"
    ),
    "savings_bullet" to mapOf(
        "vi" to "• Tỷ lệ tích lũy:",
        "en" to "• Savings rate:",
        "ja" to "• 貯蓄率:",
        "ko" to "• 저축률:",
        "zh" to "• 储蓄率:"
    ),
    "monthly_summary" to mapOf(
        "vi" to "Tổng Hợp Theo Tháng",
        "en" to "Monthly Summary",
        "ja" to "月別まとめ",
        "ko" to "월별 요약",
        "zh" to "月度汇总"
    ),
    "no_monthly_data" to mapOf(
        "vi" to "Chưa có dữ liệu tổng hợp theo tháng.",
        "en" to "No monthly summary data yet.",
        "ja" to "月別データはまだありません。",
        "ko" to "월별 요약 데이터가 없습니다.",
        "zh" to "暂无月度汇总数据。"
    ),
    "import_btn" to mapOf(
        "vi" to "↑ Nhập file",
        "en" to "↑ Import",
        "ja" to "↑ 読込",
        "ko" to "↑ 가져오기",
        "zh" to "↑ 导入"
    ),
    "export_csv_btn" to mapOf(
        "vi" to "↓ Xuất CSV",
        "en" to "↓ CSV",
        "ja" to "↓ CSV",
        "ko" to "↓ CSV",
        "zh" to "↓ 导出CSV"
    ),
    "income_total_title" to mapOf(
        "vi" to "TỔNG THU RIÊNG",
        "en" to "INCOME TOTAL",
        "ja" to "収入合計",
        "ko" to "수입 합계",
        "zh" to "收入合计"
    ),
    "expense_total_title" to mapOf(
        "vi" to "TỔNG CHI RIÊNG",
        "en" to "EXPENSE TOTAL",
        "ja" to "支出合計",
        "ko" to "지출 합계",
        "zh" to "支出合计"
    ),
    "add_income_title" to mapOf(
        "vi" to "Thêm Khoản Thu Mới (+)",
        "en" to "Add Income (+)",
        "ja" to "収入を追加 (+)",
        "ko" to "수입 추가 (+)",
        "zh" to "新增收入 (+)"
    ),
    "add_expense_title" to mapOf(
        "vi" to "Thêm Khoản Chi Mới (-)",
        "en" to "Add Expense (-)",
        "ja" to "支出を追加 (-)",
        "ko" to "지출 추가 (-)",
        "zh" to "新增支出 (-)"
    ),
    "save_income_btn" to mapOf(
        "vi" to "+ Lưu khoản thu",
        "en" to "+ Save income",
        "ja" to "+ 収入を保存",
        "ko" to "+ 수입 저장",
        "zh" to "+ 保存收入"
    ),
    "save_expense_btn" to mapOf(
        "vi" to "- Lưu khoản chi",
        "en" to "- Save expense",
        "ja" to "- 支出を保存",
        "ko" to "- 지출 저장",
        "zh" to "- 保存支出"
    ),
    "today_btn" to mapOf(
        "vi" to "Hôm nay",
        "en" to "Today",
        "ja" to "今日",
        "ko" to "오늘",
        "zh" to "今天"
    ),
    "yesterday_btn" to mapOf(
        "vi" to "Hôm qua",
        "en" to "Yesterday",
        "ja" to "昨日",
        "ko" to "어제",
        "zh" to "昨天"
    ),
    "date_label" to mapOf(
        "vi" to "Ngày giao dịch (YYYY-MM-DD)",
        "en" to "Date (YYYY-MM-DD)",
        "ja" to "日付 (YYYY-MM-DD)",
        "ko" to "날짜 (YYYY-MM-DD)",
        "zh" to "日期 (YYYY-MM-DD)"
    ),
    "category_label" to mapOf(
        "vi" to "Danh mục",
        "en" to "Category",
        "ja" to "カテゴリー",
        "ko" to "카테고리",
        "zh" to "分类"
    ),
    "amount_label" to mapOf(
        "vi" to "Số tiền",
        "en" to "Amount",
        "ja" to "金額",
        "ko" to "금액",
        "zh" to "金额"
    ),
    "payment_label" to mapOf(
        "vi" to "Hình thức thanh toán",
        "en" to "Payment method",
        "ja" to "支払方法",
        "ko" to "결제 수단",
        "zh" to "支付方式"
    ),
    "desc_label" to mapOf(
        "vi" to "Diễn giải chi tiết",
        "en" to "Description",
        "ja" to "内容",
        "ko" to "내역",
        "zh" to "明细说明"
    ),
    "note_label" to mapOf(
        "vi" to "Ghi chú (tùy chọn)",
        "en" to "Note (optional)",
        "ja" to "メモ（任意）",
        "ko" to "메모 (선택)",
        "zh" to "备注（可选）"
    ),
    "sheet_card_title" to mapOf(
        "vi" to "Liên Kết Google & Lưu Trên Google Sheet",
        "en" to "Google Account & Google Sheet Sync",
        "ja" to "Google連携とGoogleスプレッドシート保存",
        "ko" to "Google 계정 및 Google 스프레드시트 저장",
        "zh" to "关联 Google 账号并保存到 Google 表格"
    ),
    "not_signed_in" to mapOf(
        "vi" to "Chưa đăng nhập tài khoản Google",
        "en" to "Not signed in with Google",
        "ja" to "Googleアカウント未ログイン",
        "ko" to "Google 계정에 로그인되지 않음",
        "zh" to "尚未登录 Google 账号"
    ),
    "sign_in_btn" to mapOf(
        "vi" to "Đăng nhập Google",
        "en" to "Sign in Google",
        "ja" to "Googleでログイン",
        "ko" to "Google 로그인",
        "zh" to "登录 Google"
    ),
    "switch_account_btn" to mapOf(
        "vi" to "Đổi tài khoản",
        "en" to "Switch account",
        "ja" to "アカウント切替",
        "ko" to "계정 전환",
        "zh" to "切换账号"
    ),
    "sign_out_btn" to mapOf(
        "vi" to "Đăng xuất",
        "en" to "Sign out",
        "ja" to "ログアウト",
        "ko" to "로그아웃",
        "zh" to "退出登录"
    ),
    "sheet_id_placeholder" to mapOf(
        "vi" to "Dán ID từ link Google Sheet",
        "en" to "Paste ID from Google Sheet URL",
        "ja" to "GoogleスプレッドシートURLのIDを貼り付け",
        "ko" to "Google 스프레드시트 URL의 ID 붙여넣기",
        "zh" to "粘贴 Google 表格链接中的 ID"
    ),
    "save_sheet_link_btn" to mapOf(
        "vi" to "Lưu liên kết Google Sheet",
        "en" to "Save Sheet link",
        "ja" to "シート連携を保存",
        "ko" to "시트 연결 저장",
        "zh" to "保存表格关联"
    ),
    "sync_sheet_btn" to mapOf(
        "vi" to "Đồng bộ dữ liệu lên Google Sheet",
        "en" to "Sync to Google Sheet",
        "ja" to "Googleスプレッドシートへ同期",
        "ko" to "Google 스프레드시트에 동기화",
        "zh" to "同步数据到 Google 表格"
    ),
    "syncing_btn" to mapOf(
        "vi" to "Đang đồng bộ...",
        "en" to "Syncing...",
        "ja" to "同期中...",
        "ko" to "동기화 중...",
        "zh" to "正在同步..."
    ),
    "list_income" to mapOf(
        "vi" to "Danh Sách Thu Riêng",
        "en" to "Income Transactions",
        "ja" to "収入一覧",
        "ko" to "수입 내역",
        "zh" to "收入明细"
    ),
    "list_expense" to mapOf(
        "vi" to "Danh Sách Chi Riêng",
        "en" to "Expense Transactions",
        "ja" to "支出一覧",
        "ko" to "지출 내역",
        "zh" to "支出明细"
    ),
    "recent_tx" to mapOf(
        "vi" to "Giao Dịch Gần Đây",
        "en" to "Recent Transactions",
        "ja" to "最近の取引",
        "ko" to "최근 거래",
        "zh" to "近期交易"
    ),
    "empty_tx" to mapOf(
        "vi" to "Chưa có giao dịch nào trong mục này.",
        "en" to "No transactions in this section.",
        "ja" to "この項目には取引がありません。",
        "ko" to "이 항목에 거래 내역이 없습니다.",
        "zh" to "该分类下暂无交易记录。"
    )
)

fun resolveLanguageCode(mode: AppLangMode, deviceLocale: Locale = Locale.getDefault()): String {
    return when (mode) {
        AppLangMode.VI -> "vi"
        AppLangMode.EN -> "en"
        AppLangMode.JA -> "ja"
        AppLangMode.KO -> "ko"
        AppLangMode.ZH -> "zh"
        AppLangMode.AUTO_DEVICE -> {
            val base = deviceLocale.language.lowercase(Locale.ROOT).substringBefore("-").substringBefore("_")
            if (base in SUPPORTED_LANGS) base else "en"
        }
    }
}

fun trKey(langCode: String, key: String, fallback: String = key): String {
    val bucket = I18N_STRINGS[key] ?: return fallback
    return bucket[langCode] ?: bucket["en"] ?: fallback
}

fun formatMoneyMulti(amount: Long, langCode: String): String {
    return when (langCode) {
        "vi" -> "${NumberFormat.getNumberInstance(Locale("vi", "VN")).format(amount)} ₫"
        "ja" -> "¥${NumberFormat.getNumberInstance(Locale.JAPAN).format(amount)}"
        "ko" -> "₩${NumberFormat.getNumberInstance(Locale.KOREA).format(amount)}"
        "zh" -> "¥${NumberFormat.getNumberInstance(Locale.CHINA).format(amount)}"
        else -> "$${NumberFormat.getNumberInstance(Locale.US).format(amount)}"
    }
}

fun todayStr(): String = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

fun yesterdayStr(): String {
    val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(cal.time)
}

fun isValidDateStr(dateStr: String): Boolean {
    val trimmed = dateStr.trim()
    if (!trimmed.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) return false
    return try {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).apply { isLenient = false }
        sdf.parse(trimmed) != null
    } catch (_: Exception) {
        false
    }
}

fun extractMonthKey(dateStr: String): String {
    val trimmed = dateStr.trim()
    return if (trimmed.length >= 7 && trimmed[4] == '-') {
        trimmed.substring(0, 7)
    } else {
        todayStr().substring(0, 7)
    }
}

fun formatMonthLabel(monthKey: String, langCode: String): String {
    val parts = monthKey.split("-")
    return if (parts.size == 2) {
        when (langCode) {
            "vi" -> "Tháng ${parts[1]}/${parts[0]}"
            "ja" -> "${parts[0]}年${parts[1]}月"
            "ko" -> "${parts[0]}년 ${parts[1]}월"
            "zh" -> "${parts[0]}年${parts[1]}月"
            else -> "${parts[1]}/${parts[0]}"
        }
    } else {
        monthKey
    }
}

fun classifyExpenseNeed(category: String): NeedGroup {
    val normalized = category.trim().lowercase(Locale.ROOT)
    val essentialKeywords = listOf(
        "nhà", "điện", "nước", "ăn", "di chuyển", "xăng", "xe",
        "sức khỏe", "y tế", "thuốc", "giáo dục", "học", "thiết yếu",
        "house", "rent", "bill", "water", "electric", "food", "grocer",
        "transport", "fuel", "health", "medical", "education", "need",
        "家賃", "電気", "水道", "食費", "交通", "医療", "教育",
        "월세", "전기", "수도", "식비", "교통", "의료", "교육",
        "房租", "水电", "餐饮", "交通", "医疗", "教育"
    )
    return if (essentialKeywords.any { normalized.contains(it) }) {
        NeedGroup.ESSENTIAL
    } else {
        NeedGroup.FLEXIBLE
    }
}

fun buildMonthlySummaries(items: List<TransactionItem>): List<MonthlySummary> {
    return items
        .groupBy { extractMonthKey(it.date) }
        .map { (month, list) ->
            val inc = list.filter { it.isIncome }.sumOf { it.amount }
            val expItems = list.filter { !it.isIncome }
            val essential = expItems
                .filter { classifyExpenseNeed(it.category) == NeedGroup.ESSENTIAL }
                .sumOf { it.amount }
            val flexible = expItems
                .filter { classifyExpenseNeed(it.category) == NeedGroup.FLEXIBLE }
                .sumOf { it.amount }
            MonthlySummary(
                monthKey = month,
                totalIncome = inc,
                essentialExpense = essential,
                flexibleExpense = flexible
            )
        }
        .sortedByDescending { it.monthKey }
}

fun parseCleanAmount(raw: String): Long {
    val digitsOnly = raw.replace(Regex("[^0-9-]"), "")
    return digitsOnly.toLongOrNull()?.let { abs(it) } ?: 0L
}

private fun parseTransactionsJson(jsonStr: String): List<TransactionItem> {
    val arr = JSONArray(jsonStr)
    return (0 until arr.length()).mapNotNull { i ->
        val obj = arr.optJSONObject(i) ?: return@mapNotNull null
        val amount = parseCleanAmount(obj.opt("amount")?.toString() ?: "0")
        val desc = obj.optString("desc", "").trim()
        if (amount <= 0L || desc.isEmpty()) return@mapNotNull null
        val isInc = when {
            obj.has("isIncome") -> obj.optBoolean("isIncome", false)
            else -> obj.optString("type", "expense") == "income"
        }
        TransactionItem(
            id = obj.optLong("id", System.currentTimeMillis() + i),
            date = obj.optString("date", todayStr()),
            isIncome = isInc,
            category = obj.optString("category", if (isInc) "Salary" else "Food"),
            amount = amount,
            payment = obj.optString("payment", "Transfer"),
            desc = desc,
            note = obj.optString("note", "")
        )
    }
}

fun loadTransactions(context: Context): List<TransactionItem> {
    return try {
        val file = File(context.filesDir, STORAGE_FILE)
        if (!file.exists()) return emptyList()
        val raw = file.readText(Charsets.UTF_8).trim()
        if (raw.isEmpty()) return emptyList()

        val plainJson = if (raw.startsWith("[") || raw.startsWith("{")) {
            raw
        } else {
            LocalVaultCrypto.decrypt(raw)
        }
        parseTransactionsJson(plainJson)
    } catch (_: Exception) {
        emptyList()
    }
}

fun saveTransactions(context: Context, list: List<TransactionItem>) {
    try {
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("date", item.date)
                put("isIncome", item.isIncome)
                put("type", if (item.isIncome) "income" else "expense")
                put("needGroup", if (!item.isIncome) classifyExpenseNeed(item.category).enLabel else "")
                put("category", item.category)
                put("amount", item.amount)
                put("payment", item.payment)
                put("desc", item.desc)
                put("note", item.note)
            })
        }
        val encryptedPayload = LocalVaultCrypto.encrypt(arr.toString(2))
        File(context.filesDir, STORAGE_FILE).writeText(encryptedPayload, Charsets.UTF_8)
    } catch (_: Exception) {
    }
}

fun loadSavedSheetId(context: Context): String {
    return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_SHEET_ID, "") ?: ""
}

fun saveSheetId(context: Context, sheetId: String) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_SHEET_ID, sheetId.trim())
        .apply()
}

fun loadSavedLangMode(context: Context): AppLangMode {
    val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getString(KEY_LANG_MODE, AppLangMode.AUTO_DEVICE.name)
    return try {
        AppLangMode.valueOf(raw ?: AppLangMode.AUTO_DEVICE.name)
    } catch (_: Exception) {
        AppLangMode.AUTO_DEVICE
    }
}

fun saveLangMode(context: Context, mode: AppLangMode) {
    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_LANG_MODE, mode.name)
        .apply()
}

suspend fun appendTransactionsToGoogleSheet(
    context: Context,
    email: String,
    spreadsheetId: String,
    items: List<TransactionItem>,
    langCode: String
): Result<Int> = withContext(Dispatchers.IO) {
    try {
        if (spreadsheetId.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException(trKey(langCode, "sheet_id_placeholder", "Missing Google Sheet Spreadsheet ID."))
            )
        }
        if (items.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException(trKey(langCode, "empty_tx", "No transactions to sync."))
            )
        }
        val token = GoogleAuthUtil.getToken(context, email, "oauth2:$SHEETS_SCOPE")
        val rows = JSONArray().apply {
            items.forEach { t ->
                val needLabel = if (t.isIncome) {
                    trKey(langCode, "tab_income", "Income")
                } else {
                    classifyExpenseNeed(t.category).label(langCode)
                }
                put(JSONArray().apply {
                    put(t.date)
                    put(extractMonthKey(t.date))
                    put(if (t.isIncome) trKey(langCode, "tab_income", "Income") else trKey(langCode, "tab_expense", "Expense"))
                    put(needLabel)
                    put(t.category)
                    put(t.amount)
                    put(t.payment)
                    put(t.desc)
                    put(t.note)
                })
            }
        }
        val payload = JSONObject().apply {
            put("majorDimension", "ROWS")
            put("values", rows)
        }.toString()

        val endpoint = "https://sheets.googleapis.com/v4/spreadsheets/${spreadsheetId.trim()}/values/A:I:append?valueInputOption=USER_ENTERED"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            doOutput = true
        }
        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val body = if (code in 200..299) {
            conn.inputStream.bufferedReader().use { it.readText() }
        } else {
            conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $code"
        }
        conn.disconnect()

        if (code in 200..299) {
            Result.success(items.size)
        } else {
            Result.failure(RuntimeException("Sheets API ($code): $body"))
        }
    } catch (e: Exception) {
        Result.failure(e)
    }
}

fun toCsv(list: List<TransactionItem>, langCode: String): String {
    val sb = StringBuilder("\uFEFFNgay,Thang,Loai,NhuCau,DanhMuc,SoTien,HinhThuc,DienGiai,GhiChu\n")
    list.forEach { t ->
        val typeStr = if (t.isIncome) "income" else "expense"
        val needStr = if (t.isIncome) trKey(langCode, "tab_income", "Income") else classifyExpenseNeed(t.category).label(langCode)
        val safeDesc = t.desc.replace("\"", "\"\"")
        val safeNote = t.note.replace("\"", "\"\"")
        sb.append("${t.date},${extractMonthKey(t.date)},$typeStr,$needStr,${t.category},${t.amount},${t.payment},\"$safeDesc\",\"$safeNote\"\n")
    }
    return sb.toString()
}

fun parseImportedText(raw: String): List<TransactionItem> {
    val trimmed = raw.removePrefix("\uFEFF").trim()
    if (trimmed.isEmpty()) return emptyList()

    if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
        val arr = if (trimmed.startsWith("[")) JSONArray(trimmed)
        else JSONObject(trimmed).optJSONArray("transactions") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val amt = parseCleanAmount(obj.opt("amount")?.toString() ?: "0")
            val desc = (obj.optString("desc", "").ifBlank { obj.optString("dienGiai", "") }).trim()
            if (amt <= 0L || desc.isEmpty()) return@mapNotNull null
            val isInc = when {
                obj.has("isIncome") -> obj.optBoolean("isIncome", false)
                else -> obj.optString("type", "expense") == "income"
            }
            TransactionItem(
                id = obj.optLong("id", System.currentTimeMillis() + i),
                date = obj.optString("date", todayStr()),
                isIncome = isInc,
                category = obj.optString("category", if (isInc) "Salary" else "Food"),
                amount = amt,
                payment = obj.optString("payment", "Transfer"),
                desc = desc,
                note = obj.optString("note", "")
            )
        }
    }

    return trimmed.lines()
        .filter { it.isNotBlank() }
        .dropWhile { it.lowercase(Locale.ROOT).startsWith("ngay,") }
        .mapIndexedNotNull { idx, line ->
            val parts = line.split(",")
            if (parts.size < 6) return@mapIndexedNotNull null
            val hasMonthCol = parts.size >= 8 && parts[1].trim().matches(Regex("\\d{4}-\\d{2}"))
            val dateVal = parts[0].trim()
            val typeIdx = if (hasMonthCol) 2 else 1
            val catIdx = if (hasMonthCol) 4 else 2
            val amtIdx = if (hasMonthCol) 5 else 3
            val payIdx = if (hasMonthCol) 6 else 4
            val descIdx = if (hasMonthCol) 7 else 5
            val noteIdx = if (hasMonthCol) 8 else 6

            val amt = parseCleanAmount(parts.getOrElse(amtIdx) { "0" })
            val desc = parts.getOrElse(descIdx) { "" }.trim().trim('"')
            if (amt <= 0L || desc.isEmpty()) return@mapIndexedNotNull null
            val isInc = parts.getOrElse(typeIdx) { "expense" }.trim() == "income"
            TransactionItem(
                id = System.currentTimeMillis() + idx,
                date = dateVal,
                isIncome = isInc,
                category = parts.getOrElse(catIdx) { if (isInc) "Salary" else "Food" }.trim(),
                amount = amt,
                payment = parts.getOrElse(payIdx) { "Transfer" }.trim(),
                desc = desc,
                note = parts.getOrElse(noteIdx) { "" }.trim().trim('"')
            )
        }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        MobileAds.initialize(this) {
            loadAndShowAppOpenAd()
        }

        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = EmeraldPrimary,
                    background = SurfaceBg,
                    surface = Color.White
                )
            ) {
                FinanceAppScreen()
            }
        }
    }

    private fun loadAndShowAppOpenAd() {
        val request = AdRequest.Builder().build()
        AppOpenAd.load(
            this,
            AD_UNIT_APP_OPEN,
            request,
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdLoaded(ad: AppOpenAd) {
                    ad.fullScreenContentCallback = object : FullScreenContentCallback() {}
                    ad.show(this@MainActivity)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    // Ignore if ad fails to load
                }
            }
        )
    }
}

@Composable
fun FinanceAppScreen() {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()

    var langMode by remember { mutableStateOf(loadSavedLangMode(context)) }
    val deviceLocale = configuration.locales.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
    val langCode = remember(langMode, deviceLocale) { resolveLanguageCode(langMode, deviceLocale) }

    var transactions by remember { mutableStateOf(loadTransactions(context)) }
    var selectedTab by remember { mutableIntStateOf(TAB_SUMMARY) }
    var selectedMonthFilter by remember { mutableStateOf<String?>(null) }
    var statusText by remember(langCode) {
        mutableStateOf(trKey(langCode, "encrypted_status"))
    }

    var googleEmail by remember {
        mutableStateOf(GoogleSignIn.getLastSignedInAccount(context)?.email ?: "")
    }
    var spreadsheetId by remember { mutableStateOf(loadSavedSheetId(context)) }
    var isSyncing by remember { mutableStateOf(false) }

    val gso = remember {
        GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(SHEETS_SCOPE))
            .build()
    }
    val googleSignInClient = remember { GoogleSignIn.getClient(context, gso) }

    val googleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
            val account = task.result
            googleEmail = account?.email ?: ""
            statusText = if (googleEmail.isNotBlank()) {
                "Google: $googleEmail"
            } else {
                "Google OK"
            }
        } else {
            statusText = "OAuth / SHA-1"
        }
    }

    var incDate by remember { mutableStateOf(todayStr()) }
    var incCategory by remember { mutableStateOf("Salary") }
    var incAmount by remember { mutableStateOf("") }
    var incPayment by remember { mutableStateOf("Transfer") }
    var incDesc by remember { mutableStateOf("") }
    var incNote by remember { mutableStateOf("") }

    var expDate by remember { mutableStateOf(todayStr()) }
    var expCategory by remember { mutableStateOf("Food") }
    var expAmount by remember { mutableStateOf("") }
    var expPayment by remember { mutableStateOf("Cash") }
    var expDesc by remember { mutableStateOf("") }
    var expNote by remember { mutableStateOf("") }

    var pendingExportText by remember { mutableStateOf("") }

    val openFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val content = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                val imported = parseImportedText(content)
                if (imported.isEmpty()) {
                    statusText = trKey(langCode, "empty_tx")
                } else {
                    transactions = imported + transactions
                    saveTransactions(context, transactions)
                    statusText = "+${imported.size}"
                }
            } catch (_: Exception) {
                statusText = "I/O Error"
            }
        }
    }

    val createFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri: Uri? ->
        if (uri != null && pendingExportText.isNotEmpty()) {
            try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(pendingExportText.toByteArray(Charsets.UTF_8))
                }
                statusText = "OK"
            } catch (_: Exception) {
                statusText = "I/O Error"
            } finally {
                pendingExportText = ""
            }
        }
    }

    val monthlySummaries = remember(transactions) { buildMonthlySummaries(transactions) }
    val filteredTransactions = remember(transactions, selectedMonthFilter) {
        if (selectedMonthFilter == null) transactions
        else transactions.filter { extractMonthKey(it.date) == selectedMonthFilter }
    }

    val incomeList = remember(filteredTransactions) { filteredTransactions.filter { it.isIncome } }
    val expenseList = remember(filteredTransactions) { filteredTransactions.filter { !it.isIncome } }
    val totalIncome = remember(incomeList) { incomeList.sumOf { it.amount } }
    val totalExpense = remember(expenseList) { expenseList.sumOf { it.amount } }
    val essentialExpense = remember(expenseList) {
        expenseList.filter { classifyExpenseNeed(it.category) == NeedGroup.ESSENTIAL }.sumOf { it.amount }
    }
    val flexibleExpense = remember(expenseList) {
        expenseList.filter { classifyExpenseNeed(it.category) == NeedGroup.FLEXIBLE }.sumOf { it.amount }
    }
    val balance = totalIncome - totalExpense
    val savingRate = if (totalIncome > 0L) {
        ((balance.toDouble() / totalIncome.toDouble()) * 100.0).coerceAtLeast(0.0)
    } else 0.0

    val displayedList = when (selectedTab) {
        TAB_INCOME -> incomeList
        TAB_EXPENSE -> expenseList
        else -> filteredTransactions
    }

    Scaffold(
        containerColor = SurfaceBg,
        bottomBar = {
            AdMobBannerView(adUnitId = AD_UNIT_BANNER)
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    trKey(langCode, "app_title"),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = SlateDark
                )
                Text(
                    statusText,
                    fontSize = 12.sp,
                    color = EmeraldPrimary,
                    fontWeight = FontWeight.Medium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AppLangMode.entries.forEach { mode ->
                        val chipText = if (mode == AppLangMode.AUTO_DEVICE) {
                            "${mode.shortTag} (${langCode.uppercase()})"
                        } else {
                            mode.shortTag
                        }
                        FilterChip(
                            selected = langMode == mode,
                            onClick = {
                                langMode = mode
                                saveLangMode(context, mode)
                            },
                            label = { Text(chipText, fontSize = 11.sp) }
                        )
                    }
                }
            }

            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TabButton(
                        text = trKey(langCode, "tab_summary"),
                        selected = selectedTab == TAB_SUMMARY,
                        activeColor = EmeraldPrimary,
                        onClick = { selectedTab = TAB_SUMMARY },
                        modifier = Modifier.weight(1f)
                    )
                    TabButton(
                        text = "${trKey(langCode, "tab_income")} (${incomeList.size})",
                        selected = selectedTab == TAB_INCOME,
                        activeColor = EmeraldDark,
                        onClick = { selectedTab = TAB_INCOME },
                        modifier = Modifier.weight(1f)
                    )
                    TabButton(
                        text = "${trKey(langCode, "tab_expense")} (${expenseList.size})",
                        selected = selectedTab == TAB_EXPENSE,
                        activeColor = ExpenseRed,
                        onClick = { selectedTab = TAB_EXPENSE },
                        modifier = Modifier.weight(1f)
                    )
                    TabButton(
                        text = "Sheet",
                        selected = selectedTab == TAB_SHEET,
                        activeColor = SheetBlue,
                        onClick = { selectedTab = TAB_SHEET },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            when (selectedTab) {
                TAB_SUMMARY -> {
                    if (monthlySummaries.isNotEmpty()) {
                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = selectedMonthFilter == null,
                                    onClick = { selectedMonthFilter = null },
                                    label = { Text(trKey(langCode, "all_months")) }
                                )
                                monthlySummaries.forEach { m ->
                                    FilterChip(
                                        selected = selectedMonthFilter == m.monthKey,
                                        onClick = { selectedMonthFilter = m.monthKey },
                                        label = { Text(formatMonthLabel(m.monthKey, langCode)) }
                                    )
                                }
                            }
                        }
                    }

                    item {
                        KpiCard(
                            title = if (selectedMonthFilter == null) {
                                trKey(langCode, "current_balance")
                            } else {
                                "${trKey(langCode, "current_balance")} • ${formatMonthLabel(selectedMonthFilter!!, langCode)}"
                            },
                            value = formatMoneyMulti(balance, langCode),
                            valueColor = Color.White,
                            bgColor = EmeraldPrimary
                        )
                    }

                    item {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(modifier = Modifier.weight(1f)) {
                                KpiCard(trKey(langCode, "total_income"), formatMoneyMulti(totalIncome, langCode), EmeraldPrimary, Color.White)
                            }
                            Box(modifier = Modifier.weight(1f)) {
                                KpiCard(trKey(langCode, "total_expense"), formatMoneyMulti(totalExpense, langCode), ExpenseRed, Color.White)
                            }
                        }
                    }

                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    trKey(langCode, "needs_breakdown"),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = SlateDark
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(trKey(langCode, "essential_bullet"), fontSize = 13.sp, color = Color(0xFF334155))
                                    Text(
                                        formatMoneyMulti(essentialExpense, langCode),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = EmeraldDark
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(trKey(langCode, "flexible_bullet"), fontSize = 13.sp, color = Color(0xFF334155))
                                    Text(
                                        formatMoneyMulti(flexibleExpense, langCode),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ExpenseRed
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(trKey(langCode, "savings_bullet"), fontSize = 13.sp, color = Color(0xFF334155))
                                    Text(
                                        String.format(Locale.ROOT, "%.1f%%", savingRate),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = SlateDark
                                    )
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            trKey(langCode, "monthly_summary"),
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = SlateDark
                        )
                    }

                    if (monthlySummaries.isEmpty()) {
                        item {
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.White),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    trKey(langCode, "no_monthly_data"),
                                    modifier = Modifier.padding(16.dp),
                                    fontSize = 13.sp,
                                    color = Color(0xFF64748B)
                                )
                            }
                        }
                    } else {
                        items(monthlySummaries, key = { it.monthKey }) { m ->
                            Card(
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.White),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            formatMonthLabel(m.monthKey, langCode),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            color = SlateDark
                                        )
                                        Text(
                                            formatMoneyMulti(m.balance, langCode),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            color = if (m.balance >= 0L) EmeraldPrimary else ExpenseRed
                                        )
                                    }
                                    Text(
                                        "${trKey(langCode, "tab_income")}: +${formatMoneyMulti(m.totalIncome, langCode)}  •  ${trKey(langCode, "tab_expense")}: -${formatMoneyMulti(m.totalExpense, langCode)}",
                                        fontSize = 12.sp,
                                        color = Color(0xFF334155)
                                    )
                                    Text(
                                        "${NeedGroup.ESSENTIAL.label(langCode)}: ${formatMoneyMulti(m.essentialExpense, langCode)}  •  ${NeedGroup.FLEXIBLE.label(langCode)}: ${formatMoneyMulti(m.flexibleExpense, langCode)}",
                                        fontSize = 12.sp,
                                        color = Color(0xFF64748B)
                                    )
                                }
                            }
                        }
                    }

                    item {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(
                                onClick = { openFileLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f)
                            ) { Text(trKey(langCode, "import_btn")) }

                            OutlinedButton(
                                onClick = {
                                    pendingExportText = toCsv(filteredTransactions, langCode)
                                    createFileLauncher.launch("finance-summary.csv")
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text(trKey(langCode, "export_csv_btn")) }

                            OutlinedButton(
                                onClick = {
                                    val arr = JSONArray()
                                    filteredTransactions.forEach { t ->
                                        arr.put(JSONObject().apply {
                                            put("id", t.id)
                                            put("date", t.date)
                                            put("month", extractMonthKey(t.date))
                                            put("type", if (t.isIncome) "income" else "expense")
                                            put("needGroup", if (!t.isIncome) classifyExpenseNeed(t.category).enLabel else "")
                                            put("category", t.category)
                                            put("amount", t.amount)
                                            put("payment", t.payment)
                                            put("desc", t.desc)
                                            put("note", t.note)
                                        })
                                    }
                                    pendingExportText = arr.toString(2)
                                    createFileLauncher.launch("finance-summary.json")
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("JSON") }
                        }
                    }
                }

                TAB_INCOME -> {
                    item {
                        KpiCard(trKey(langCode, "income_total_title"), formatMoneyMulti(totalIncome, langCode), Color.White, EmeraldPrimary)
                    }
                    item {
                        EntryCard(
                            langCode = langCode,
                            title = trKey(langCode, "add_income_title"),
                            accentColor = EmeraldPrimary,
                            date = incDate,
                            onDateChange = { incDate = it },
                            category = incCategory,
                            onCategoryChange = { incCategory = it },
                            amount = incAmount,
                            onAmountChange = { incAmount = it },
                            payment = incPayment,
                            onPaymentChange = { incPayment = it },
                            desc = incDesc,
                            onDescChange = { incDesc = it },
                            note = incNote,
                            onNoteChange = { incNote = it },
                            buttonText = trKey(langCode, "save_income_btn"),
                            onSave = {
                                val amt = parseCleanAmount(incAmount)
                                val desc = incDesc.trim()
                                if (amt <= 0L || desc.isEmpty()) {
                                    statusText = "!"
                                    return@EntryCard
                                }
                                val finalDate = if (isValidDateStr(incDate)) incDate.trim() else todayStr()
                                val newItem = TransactionItem(
                                    id = System.currentTimeMillis(),
                                    date = finalDate,
                                    isIncome = true,
                                    category = incCategory.trim().ifBlank { "Salary" },
                                    amount = amt,
                                    payment = incPayment.trim().ifBlank { "Transfer" },
                                    desc = desc,
                                    note = incNote.trim()
                                )
                                transactions = listOf(newItem) + transactions
                                saveTransactions(context, transactions)
                                incAmount = ""
                                incDesc = ""
                                incNote = ""
                                statusText = "+ $finalDate"
                            }
                        )
                    }
                }

                TAB_EXPENSE -> {
                    item {
                        KpiCard(trKey(langCode, "expense_total_title"), formatMoneyMulti(totalExpense, langCode), Color.White, ExpenseRed)
                    }
                    item {
                        EntryCard(
                            langCode = langCode,
                            title = trKey(langCode, "add_expense_title"),
                            accentColor = ExpenseRed,
                            date = expDate,
                            onDateChange = { expDate = it },
                            category = expCategory,
                            onCategoryChange = { expCategory = it },
                            amount = expAmount,
                            onAmountChange = { expAmount = it },
                            payment = expPayment,
                            onPaymentChange = { expPayment = it },
                            desc = expDesc,
                            onDescChange = { expDesc = it },
                            note = expNote,
                            onNoteChange = { expNote = it },
                            buttonText = trKey(langCode, "save_expense_btn"),
                            onSave = {
                                val amt = parseCleanAmount(expAmount)
                                val desc = expDesc.trim()
                                if (amt <= 0L || desc.isEmpty()) {
                                    statusText = "!"
                                    return@EntryCard
                                }
                                val finalDate = if (isValidDateStr(expDate)) expDate.trim() else todayStr()
                                val newItem = TransactionItem(
                                    id = System.currentTimeMillis(),
                                    date = finalDate,
                                    isIncome = false,
                                    category = expCategory.trim().ifBlank { "Food" },
                                    amount = amt,
                                    payment = expPayment.trim().ifBlank { "Cash" },
                                    desc = desc,
                                    note = expNote.trim()
                                )
                                transactions = listOf(newItem) + transactions
                                saveTransactions(context, transactions)
                                expAmount = ""
                                expDesc = ""
                                expNote = ""
                                statusText = "- $finalDate"
                            }
                        )
                    }
                }

                TAB_SHEET -> {
                    item {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    trKey(langCode, "sheet_card_title"),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                                Text(
                                    if (googleEmail.isNotBlank()) googleEmail
                                    else trKey(langCode, "not_signed_in"),
                                    fontSize = 12.sp,
                                    color = if (googleEmail.isNotBlank()) EmeraldPrimary else Color(0xFF64748B)
                                )

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Button(
                                        onClick = { googleSignInLauncher.launch(googleSignInClient.signInIntent) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            if (googleEmail.isNotBlank()) trKey(langCode, "switch_account_btn")
                                            else trKey(langCode, "sign_in_btn")
                                        )
                                    }
                                    if (googleEmail.isNotBlank()) {
                                        OutlinedButton(
                                            onClick = {
                                                googleSignInClient.signOut().addOnCompleteListener {
                                                    googleEmail = ""
                                                    statusText = trKey(langCode, "not_signed_in")
                                                }
                                            }
                                        ) {
                                            Text(trKey(langCode, "sign_out_btn"))
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = spreadsheetId,
                                    onValueChange = { spreadsheetId = it },
                                    label = { Text("Spreadsheet ID") },
                                    placeholder = { Text(trKey(langCode, "sheet_id_placeholder")) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                Button(
                                    onClick = {
                                        saveSheetId(context, spreadsheetId)
                                        statusText = "ID OK"
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(trKey(langCode, "save_sheet_link_btn"))
                                }

                                Button(
                                    enabled = !isSyncing,
                                    onClick = {
                                        if (googleEmail.isBlank()) {
                                            statusText = trKey(langCode, "not_signed_in")
                                            return@Button
                                        }
                                        saveSheetId(context, spreadsheetId)
                                        isSyncing = true
                                        scope.launch {
                                            val res = appendTransactionsToGoogleSheet(
                                                context = context,
                                                email = googleEmail,
                                                spreadsheetId = spreadsheetId,
                                                items = transactions,
                                                langCode = langCode
                                            )
                                            isSyncing = false
                                            statusText = res.fold(
                                                onSuccess = { count -> "Sheet +$count" },
                                                onFailure = { err -> err.message ?: "Error" }
                                            )
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SheetBlue,
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        if (isSyncing) trKey(langCode, "syncing_btn")
                                        else trKey(langCode, "sync_sheet_btn")
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (selectedTab != TAB_SHEET) {
                item {
                    val sectionTitle = when (selectedTab) {
                        TAB_INCOME -> trKey(langCode, "list_income")
                        TAB_EXPENSE -> trKey(langCode, "list_expense")
                        else -> trKey(langCode, "recent_tx")
                    }
                    Text(sectionTitle, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = SlateDark)
                }

                if (displayedList.isEmpty()) {
                    item {
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White)
                        ) {
                            Text(
                                trKey(langCode, "empty_tx"),
                                modifier = Modifier.padding(16.dp),
                                fontSize = 13.sp,
                                color = Color(0xFF64748B)
                            )
                        }
                    }
                } else {
                    items(displayedList, key = { it.id }) { item ->
                        val needTag = if (!item.isIncome) " • ${classifyExpenseNeed(item.category).label(langCode)}" else ""
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = Color.White)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.desc, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text(
                                        "${item.date} • ${item.category}$needTag • ${item.payment}",
                                        fontSize = 11.sp,
                                        color = Color(0xFF64748B)
                                    )
                                    if (item.note.isNotBlank()) {
                                        Text(item.note, fontSize = 11.sp, color = Color(0xFF94A3B8))
                                    }
                                }
                                Text(
                                    text = "${if (item.isIncome) "+" else "-"}${formatMoneyMulti(item.amount, langCode)}",
                                    fontWeight = FontWeight.Bold,
                                    color = if (item.isIncome) EmeraldPrimary else ExpenseRed
                                )
                                TextButton(onClick = {
                                    transactions = transactions.filterNot { it.id == item.id }
                                    saveTransactions(context, transactions)
                                    statusText = "-1"
                                }) { Text("✕", color = Color(0xFF94A3B8)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AdMobBannerView(adUnitId: String) {
    val context = LocalContext.current
    val adView = remember {
        AdView(context).apply {
            setAdSize(AdSize.BANNER)
            this.adUnitId = adUnitId
            loadAd(AdRequest.Builder().build())
        }
    }

    DisposableEffect(adView) {
        onDispose {
            adView.destroy()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White)
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(factory = { adView })
    }
}

@Composable
fun TabButton(
    text: String,
    selected: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) activeColor else Color.White,
            contentColor = if (selected) Color.White else Color(0xFF334155)
        ),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
        modifier = modifier
    ) {
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
fun EntryCard(
    langCode: String,
    title: String,
    accentColor: Color,
    date: String,
    onDateChange: (String) -> Unit,
    category: String,
    onCategoryChange: (String) -> Unit,
    amount: String,
    onAmountChange: (String) -> Unit,
    payment: String,
    onPaymentChange: (String) -> Unit,
    desc: String,
    onDescChange: (String) -> Unit,
    note: String,
    onNoteChange: (String) -> Unit,
    buttonText: String,
    onSave: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = accentColor)

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = { onDateChange(todayStr()) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(trKey(langCode, "today_btn"), fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { onDateChange(yesterdayStr()) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(trKey(langCode, "yesterday_btn"), fontSize = 12.sp)
                }
            }

            OutlinedTextField(
                value = date,
                onValueChange = onDateChange,
                label = { Text(trKey(langCode, "date_label")) },
                placeholder = { Text("2026-12-13") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = category,
                onValueChange = onCategoryChange,
                label = { Text(trKey(langCode, "category_label")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = amount,
                onValueChange = onAmountChange,
                label = { Text(trKey(langCode, "amount_label")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = payment,
                onValueChange = onPaymentChange,
                label = { Text(trKey(langCode, "payment_label")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = desc,
                onValueChange = onDescChange,
                label = { Text(trKey(langCode, "desc_label")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = note,
                onValueChange = onNoteChange,
                label = { Text(trKey(langCode, "note_label")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = onSave,
                colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(buttonText)
            }
        }
    }
}

@Composable
fun KpiCard(title: String, value: String, valueColor: Color, bgColor: Color) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                title,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (bgColor == Color.White) Color(0xFF64748B) else Color.White.copy(alpha = 0.85f)
            )
            Text(
                value,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
