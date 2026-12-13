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

enum class NeedGroup(val label: String) {
    ESSENTIAL("Thiết yếu"),
    FLEXIBLE("Linh hoạt")
}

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
        require(parts.size == 2) { "Dữ liệu mã hóa không hợp lệ" }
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

fun formatVnd(amount: Long): String {
    val nf = NumberFormat.getNumberInstance(Locale("vi", "VN"))
    return "${nf.format(amount)} ₫"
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

fun formatMonthLabel(monthKey: String): String {
    val parts = monthKey.split("-")
    return if (parts.size == 2) "Tháng ${parts[1]}/${parts[0]}" else monthKey
}

fun classifyExpenseNeed(category: String): NeedGroup {
    val normalized = category.trim().lowercase(Locale("vi", "VN"))
    val essentialKeywords = listOf(
        "nhà", "điện", "nước", "ăn", "di chuyển", "xăng", "xe",
        "sức khỏe", "y tế", "thuốc", "giáo dục", "học", "thiết yếu"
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
            category = obj.optString("category", if (isInc) "Lương" else "Ăn uống"),
            amount = amount,
            payment = obj.optString("payment", "Chuyển khoản"),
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
                put("needGroup", if (!item.isIncome) classifyExpenseNeed(item.category).label else "")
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

suspend fun appendTransactionsToGoogleSheet(
    context: Context,
    email: String,
    spreadsheetId: String,
    items: List<TransactionItem>
): Result<Int> = withContext(Dispatchers.IO) {
    try {
        if (spreadsheetId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Chưa nhập Spreadsheet ID của Google Sheet."))
        }
        if (items.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Không có giao dịch nào để đồng bộ."))
        }
        val token = GoogleAuthUtil.getToken(context, email, "oauth2:$SHEETS_SCOPE")
        val rows = JSONArray().apply {
            items.forEach { t ->
                val needLabel = if (t.isIncome) "Thu nhập" else classifyExpenseNeed(t.category).label
                put(JSONArray().apply {
                    put(t.date)
                    put(extractMonthKey(t.date))
                    put(if (t.isIncome) "Thu nhập" else "Chi tiêu")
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
            Result.failure(RuntimeException("Sheets API lỗi ($code): $body"))
        }
    } catch (e: Exception) {
        Result.failure(e)
    }
}

fun toCsv(list: List<TransactionItem>): String {
    val sb = StringBuilder("\uFEFFNgay,Thang,Loai,NhuCau,DanhMuc,SoTien,HinhThuc,DienGiai,GhiChu\n")
    list.forEach { t ->
        val typeStr = if (t.isIncome) "income" else "expense"
        val needStr = if (t.isIncome) "Thu nhập" else classifyExpenseNeed(t.category).label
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
                category = obj.optString("category", if (isInc) "Lương" else "Ăn uống"),
                amount = amt,
                payment = obj.optString("payment", "Chuyển khoản"),
                desc = desc,
                note = obj.optString("note", "")
            )
        }
    }

    return trimmed.lines()
        .filter { it.isNotBlank() }
        .dropWhile { it.lowercase(Locale.getDefault()).startsWith("ngay,") }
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
                category = parts.getOrElse(catIdx) { if (isInc) "Lương" else "Ăn uống" }.trim(),
                amount = amt,
                payment = parts.getOrElse(payIdx) { "Chuyển khoản" }.trim(),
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
                    // Bỏ qua nếu chưa tải được quảng cáo
                }
            }
        )
    }
}

@Composable
fun FinanceAppScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var transactions by remember { mutableStateOf(loadTransactions(context)) }
    var selectedTab by remember { mutableIntStateOf(TAB_SUMMARY) }
    var selectedMonthFilter by remember { mutableStateOf<String?>(null) }
    var statusText by remember { mutableStateOf("Mã hóa AES/GCM ($STORAGE_FILE)") }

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
                "Đã đăng nhập Google: $googleEmail"
            } else {
                "Đã đăng nhập Google."
            }
        } else {
            statusText = "Chưa hoàn tất đăng nhập Google (kiểm tra SHA-1 / OAuth Client ID)."
        }
    }

    // Form Thu (+) kèm ngày lựa chọn
    var incDate by remember { mutableStateOf(todayStr()) }
    var incCategory by remember { mutableStateOf("Lương") }
    var incAmount by remember { mutableStateOf("") }
    var incPayment by remember { mutableStateOf("Chuyển khoản") }
    var incDesc by remember { mutableStateOf("") }
    var incNote by remember { mutableStateOf("") }

    // Form Chi (-) kèm ngày lựa chọn
    var expDate by remember { mutableStateOf(todayStr()) }
    var expCategory by remember { mutableStateOf("Ăn uống") }
    var expAmount by remember { mutableStateOf("") }
    var expPayment by remember { mutableStateOf("Tiền mặt") }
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
                    statusText = "Không tìm thấy giao dịch hợp lệ trong file."
                } else {
                    transactions = imported + transactions
                    saveTransactions(context, transactions)
                    statusText = "Đã nhập & mã hóa ${imported.size} giao dịch."
                }
            } catch (_: Exception) {
                statusText = "Lỗi khi đọc file sao lưu."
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
                statusText = "Đã xuất file sao lưu thành công."
            } catch (_: Exception) {
                statusText = "Lỗi khi ghi file xuất."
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
                    "Quản Lý Thu Chi Hằng Ngày",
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
            }

            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TabButton(
                        text = "Tổng hợp",
                        selected = selectedTab == TAB_SUMMARY,
                        activeColor = EmeraldPrimary,
                        onClick = { selectedTab = TAB_SUMMARY },
                        modifier = Modifier.weight(1f)
                    )
                    TabButton(
                        text = "Thu (${incomeList.size})",
                        selected = selectedTab == TAB_INCOME,
                        activeColor = EmeraldDark,
                        onClick = { selectedTab = TAB_INCOME },
                        modifier = Modifier.weight(1f)
                    )
                    TabButton(
                        text = "Chi (${expenseList.size})",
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
                                    label = { Text("Tất cả tháng") }
                                )
                                monthlySummaries.forEach { m ->
                                    FilterChip(
                                        selected = selectedMonthFilter == m.monthKey,
                                        onClick = { selectedMonthFilter = m.monthKey },
                                        label = { Text(formatMonthLabel(m.monthKey)) }
                                    )
                                }
                            }
                        }
                    }

                    item {
                        KpiCard(
                            title = if (selectedMonthFilter == null) "SỐ DƯ HIỆN TẠI" else "SỐ DƯ ${formatMonthLabel(selectedMonthFilter!!).uppercase()}",
                            value = formatVnd(balance),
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
                                KpiCard("TỔNG THU", formatVnd(totalIncome), EmeraldPrimary, Color.White)
                            }
                            Box(modifier = Modifier.weight(1f)) {
                                KpiCard("TỔNG CHI", formatVnd(totalExpense), ExpenseRed, Color.White)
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
                                    "Phân Bổ Chi Tiêu Theo Nhu Cầu",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = SlateDark
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("• Nhu cầu thiết yếu:", fontSize = 13.sp, color = Color(0xFF334155))
                                    Text(
                                        formatVnd(essentialExpense),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = EmeraldDark
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("• Chi tiêu linh hoạt:", fontSize = 13.sp, color = Color(0xFF334155))
                                    Text(
                                        formatVnd(flexibleExpense),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = ExpenseRed
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("• Tỷ lệ tích lũy:", fontSize = 13.sp, color = Color(0xFF334155))
                                    Text(
                                        String.format(Locale("vi", "VN"), "%.1f%%", savingRate),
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
                            "Tổng Hợp Theo Tháng",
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
                                    "Chưa có dữ liệu tổng hợp theo tháng.",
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
                                            formatMonthLabel(m.monthKey),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp,
                                            color = SlateDark
                                        )
                                        Text(
                                            "Dư: ${formatVnd(m.balance)}",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            color = if (m.balance >= 0L) EmeraldPrimary else ExpenseRed
                                        )
                                    }
                                    Text(
                                        "Thu: +${formatVnd(m.totalIncome)}  •  Tổng chi: -${formatVnd(m.totalExpense)}",
                                        fontSize = 12.sp,
                                        color = Color(0xFF334155)
                                    )
                                    Text(
                                        "Thiết yếu: ${formatVnd(m.essentialExpense)}  •  Linh hoạt: ${formatVnd(m.flexibleExpense)}",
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
                            ) { Text("↑ Nhập file") }

                            OutlinedButton(
                                onClick = {
                                    pendingExportText = toCsv(filteredTransactions)
                                    createFileLauncher.launch("thu-chi-tong-hop.csv")
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("↓ Xuất CSV") }

                            OutlinedButton(
                                onClick = {
                                    val arr = JSONArray()
                                    filteredTransactions.forEach { t ->
                                        arr.put(JSONObject().apply {
                                            put("id", t.id)
                                            put("date", t.date)
                                            put("month", extractMonthKey(t.date))
                                            put("type", if (t.isIncome) "income" else "expense")
                                            put("needGroup", if (!t.isIncome) classifyExpenseNeed(t.category).label else "")
                                            put("category", t.category)
                                            put("amount", t.amount)
                                            put("payment", t.payment)
                                            put("desc", t.desc)
                                            put("note", t.note)
                                        })
                                    }
                                    pendingExportText = arr.toString(2)
                                    createFileLauncher.launch("thu-chi-tong-hop.json")
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("JSON") }
                        }
                    }
                }

                TAB_INCOME -> {
                    item {
                        KpiCard("TỔNG THU RIÊNG", formatVnd(totalIncome), Color.White, EmeraldPrimary)
                    }
                    item {
                        EntryCard(
                            title = "Thêm Khoản Thu Mới (+)",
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
                            buttonText = "+ Lưu khoản thu",
                            onSave = {
                                val amt = parseCleanAmount(incAmount)
                                val desc = incDesc.trim()
                                if (amt <= 0L || desc.isEmpty()) {
                                    statusText = "Nhập Số tiền thu (>0) và Diễn giải trước khi lưu."
                                    return@EntryCard
                                }
                                val finalDate = if (isValidDateStr(incDate)) incDate.trim() else todayStr()
                                val newItem = TransactionItem(
                                    id = System.currentTimeMillis(),
                                    date = finalDate,
                                    isIncome = true,
                                    category = incCategory.trim().ifBlank { "Lương" },
                                    amount = amt,
                                    payment = incPayment.trim().ifBlank { "Chuyển khoản" },
                                    desc = desc,
                                    note = incNote.trim()
                                )
                                transactions = listOf(newItem) + transactions
                                saveTransactions(context, transactions)
                                incAmount = ""
                                incDesc = ""
                                incNote = ""
                                statusText = "Đã lưu khoản thu ngày $finalDate."
                            }
                        )
                    }
                }

                TAB_EXPENSE -> {
                    item {
                        KpiCard("TỔNG CHI RIÊNG", formatVnd(totalExpense), Color.White, ExpenseRed)
                    }
                    item {
                        EntryCard(
                            title = "Thêm Khoản Chi Mới (-)",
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
                            buttonText = "- Lưu khoản chi",
                            onSave = {
                                val amt = parseCleanAmount(expAmount)
                                val desc = expDesc.trim()
                                if (amt <= 0L || desc.isEmpty()) {
                                    statusText = "Nhập Số tiền chi (>0) và Diễn giải trước khi lưu."
                                    return@EntryCard
                                }
                                val finalDate = if (isValidDateStr(expDate)) expDate.trim() else todayStr()
                                val newItem = TransactionItem(
                                    id = System.currentTimeMillis(),
                                    date = finalDate,
                                    isIncome = false,
                                    category = expCategory.trim().ifBlank { "Ăn uống" },
                                    amount = amt,
                                    payment = expPayment.trim().ifBlank { "Tiền mặt" },
                                    desc = desc,
                                    note = expNote.trim()
                                )
                                transactions = listOf(newItem) + transactions
                                saveTransactions(context, transactions)
                                expAmount = ""
                                expDesc = ""
                                expNote = ""
                                statusText = "Đã lưu khoản chi ngày $finalDate."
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
                                    "Liên Kết Google & Lưu Trên Google Sheet",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                                Text(
                                    if (googleEmail.isNotBlank()) "Tài khoản: $googleEmail"
                                    else "Chưa đăng nhập tài khoản Google",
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
                                        Text(if (googleEmail.isNotBlank()) "Đổi tài khoản" else "Đăng nhập Google")
                                    }
                                    if (googleEmail.isNotBlank()) {
                                        OutlinedButton(
                                            onClick = {
                                                googleSignInClient.signOut().addOnCompleteListener {
                                                    googleEmail = ""
                                                    statusText = "Đã đăng xuất tài khoản Google."
                                                }
                                            }
                                        ) {
                                            Text("Đăng xuất")
                                        }
                                    }
                                }

                                OutlinedTextField(
                                    value = spreadsheetId,
                                    onValueChange = { spreadsheetId = it },
                                    label = { Text("Google Spreadsheet ID") },
                                    placeholder = { Text("Dán ID từ link Google Sheet") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )

                                Button(
                                    onClick = {
                                        saveSheetId(context, spreadsheetId)
                                        statusText = "Đã lưu Spreadsheet ID."
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Lưu liên kết Google Sheet")
                                }

                                Button(
                                    enabled = !isSyncing,
                                    onClick = {
                                        if (googleEmail.isBlank()) {
                                            statusText = "Vui lòng đăng nhập tài khoản Google trước."
                                            return@Button
                                        }
                                        saveSheetId(context, spreadsheetId)
                                        isSyncing = true
                                        scope.launch {
                                            val res = appendTransactionsToGoogleSheet(
                                                context = context,
                                                email = googleEmail,
                                                spreadsheetId = spreadsheetId,
                                                items = transactions
                                            )
                                            isSyncing = false
                                            statusText = res.fold(
                                                onSuccess = { count -> "Đã lưu $count giao dịch lên Google Sheet." },
                                                onFailure = { err -> err.message ?: "Đồng bộ Google Sheet thất bại." }
                                            )
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SheetBlue,
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (isSyncing) "Đang đồng bộ..." else "Đồng bộ dữ liệu lên Google Sheet")
                                }
                            }
                        }
                    }
                }
            }

            if (selectedTab != TAB_SHEET) {
                item {
                    val sectionTitle = when (selectedTab) {
                        TAB_INCOME -> "Danh Sách Thu Riêng"
                        TAB_EXPENSE -> "Danh Sách Chi Riêng"
                        else -> "Giao Dịch Gần Đây"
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
                                "Chưa có giao dịch nào trong mục này.",
                                modifier = Modifier.padding(16.dp),
                                fontSize = 13.sp,
                                color = Color(0xFF64748B)
                            )
                        }
                    }
                } else {
                    items(displayedList, key = { it.id }) { item ->
                        val needTag = if (!item.isIncome) " • ${classifyExpenseNeed(item.category).label}" else ""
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
                                    text = "${if (item.isIncome) "+" else "-"}${formatVnd(item.amount)}",
                                    fontWeight = FontWeight.Bold,
                                    color = if (item.isIncome) EmeraldPrimary else ExpenseRed
                                )
                                TextButton(onClick = {
                                    transactions = transactions.filterNot { it.id == item.id }
                                    saveTransactions(context, transactions)
                                    statusText = "Đã xóa 1 giao dịch."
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

            // Chọn nhanh ngày hoặc nhập YYYY-MM-DD
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = { onDateChange(todayStr()) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Hôm nay", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { onDateChange(yesterdayStr()) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Hôm qua", fontSize = 12.sp)
                }
            }

            OutlinedTextField(
                value = date,
                onValueChange = onDateChange,
                label = { Text("Ngày giao dịch (YYYY-MM-DD)") },
                placeholder = { Text("Ví dụ: 2026-12-13") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = category,
                onValueChange = onCategoryChange,
                label = { Text("Danh mục (VD: Ăn uống, Điện nước, Mua sắm...)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = amount,
                onValueChange = onAmountChange,
                label = { Text("Số tiền (VNĐ)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = payment,
                onValueChange = onPaymentChange,
                label = { Text("Hình thức thanh toán") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = desc,
                onValueChange = onDescChange,
                label = { Text("Diễn giải chi tiết") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = note,
                onValueChange = onNoteChange,
                label = { Text("Ghi chú (tùy chọn)") },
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
