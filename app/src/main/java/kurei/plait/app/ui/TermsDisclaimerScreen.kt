package kurei.plait.app.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale

object TermsStore {
    private const val PREFS_NAME = "plait_terms_prefs"
    private const val KEY_ACCEPTED = "terms_accepted_v1"
    private const val KEY_MEMBER_REGISTERED = "member_registered_v1"

    fun isAccepted(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ACCEPTED, false)

    fun setAccepted(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ACCEPTED, true)
            .apply()
    }

    /**
     * Registers this install once in Supabase `app_members` (keyed by app_id + SHA-256 of public IP)
     * strictly after the user accepts the Terms of Use. Retries on next launch if offline.
     */
    suspend fun registerMemberIfNeeded(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACCEPTED, false)) return
        if (prefs.getBoolean(KEY_MEMBER_REGISTERED, false)) return

        val supaUrl = kurei.plait.app.BuildConfig.SUPABASE_URL.trim().trimEnd('/')
        val supaKey = kurei.plait.app.BuildConfig.SUPABASE_PUBLISHABLE_KEY.trim()
        if (supaUrl.isBlank() || supaKey.isBlank()) return

        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val client = kurei.plait.app.data.remote.PlaitNetwork.client.newBuilder()
                    .connectTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val ipEndpoints = listOf(
                    "https://api.ipify.org",
                    "https://icanhazip.com",
                    "https://checkip.amazonaws.com",
                )
                var publicIp: String? = null
                for (ep in ipEndpoints) {
                    val fetched = runCatching {
                        val req = okhttp3.Request.Builder().url(ep).get().build()
                        client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.string()?.trim() else null
                        }
                    }.getOrNull()
                    if (!fetched.isNullOrBlank() && fetched.length in 7..45 && !fetched.contains('<')) {
                        publicIp = fetched
                        break
                    }
                }
                val ip = publicIp ?: return@runCatching

                val digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest("plait-member-v1:$ip".toByteArray(Charsets.UTF_8))
                val ipHash = digest.joinToString("") { "%02x".format(it) }

                val bodyJson = org.json.JSONObject()
                    .put("app_id", kurei.plait.app.data.feedback.FeedbackServerChecker.APP_ID)
                    .put("ip_hash", ipHash)
                    .put("first_seen_at", System.currentTimeMillis())
                    .toString()

                val mediaType = "application/json; charset=utf-8".toMediaType()
                val postReq = okhttp3.Request.Builder()
                    .url("$supaUrl/rest/v1/app_members?on_conflict=app_id,ip_hash")
                    .post(bodyJson.toRequestBody(mediaType))
                    .header("apikey", supaKey)
                    .header("Authorization", "Bearer $supaKey")
                    .header("Prefer", "resolution=ignore-duplicates,return=minimal")
                    .build()

                client.newCall(postReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        prefs.edit().putBoolean(KEY_MEMBER_REGISTERED, true).apply()
                    }
                }
            }
        }
    }
}

@Composable
fun TermsDisclaimerScreen(
    onLanguageSelected: (kurei.plait.app.data.AppLanguage) -> Unit = {},
    onAgree: (kurei.plait.app.data.AppLanguage) -> Unit,
    onDisagreeAndClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val defaultLang = remember {
        when (Locale.getDefault().language.lowercase(Locale.US)) {
            "ar" -> "ar"
            "fr" -> "fr"
            else -> "en"
        }
    }
    var selectedLang by remember { mutableStateOf(defaultLang) }
    var userChangedLang by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }

    val dir = if (selectedLang == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr

    val title = when (selectedLang) {
        "ar" -> "شروط الاستخدام وإخلاء المسؤولية"
        "fr" -> "Conditions d'utilisation et clause de non-responsabilité"
        else -> "Terms of Use & Disclaimer"
    }

    val paragraph1 = when (selectedLang) {
        "ar" -> "PlaiT هو أداة لتنظيم وتشغيل المقاطع الصوتية فقط. وكما أن صانع السكين لا يتحمل مسؤولية من يسيء استخدامها، فإن مطوّر هذا التطبيق يتبرأ تماماً ولا يتحمل أي مسؤولية أو وزر عن أي محتوى يستمع إليه المستخدم عبر التطبيق، وخاصة أي محتوى محرّم أو لا يرضي الله (كالموسيقى المحرّمة أو غيرها)."
        "fr" -> "PlaiT est uniquement un outil destiné à organiser et écouter des contenus audio. Tout comme le fabricant d'un couteau n'est pas responsable de la personne qui en fait un mauvais usage, le développeur de cette application décline toute responsabilité quant au contenu que vous choisissez d'écouter, de télécharger ou de lire — y compris tout contenu nuisible, inapproprié ou déplaisant à Dieu (tel que la musique ou tout autre contenu)."
        else -> "PlaiT is simply a tool for organizing and playing audio. Just as the maker of a knife is not responsible for someone who misuses it, the developer of this app holds zero responsibility for what you choose to listen to, download, or play using it — including any content that is harmful, inappropriate, or displeasing to God (such as music or anything else you choose to play)."
    }

    val paragraph2 = when (selectedLang) {
        "ar" -> "استخدامك لهذا التطبيق يعني إقرارك بأنك تتحمل المسؤولية الكاملة وحدك عن كل ما تستمع إليه أو تحمّله أو تشاركه من خلاله."
        "fr" -> "En utilisant cette application, vous reconnaissez assumer l'entière et unique responsabilité de tout ce que vous écoutez via PlaiT."
        else -> "By using this app, you acknowledge that you alone bear full responsibility for everything you listen to through PlaiT."
    }

    val checkboxLabel = when (selectedLang) {
        "ar" -> "أوافق على الشروط وأتحمل المسؤولية الكاملة عن استخدامي للتطبيق"
        "fr" -> "J'accepte ces conditions et j'assume l'entière responsabilité de mon utilisation"
        else -> "I agree to these terms and take full responsibility for my use of this app"
    }

    val agreeLabel = when (selectedLang) {
        "ar" -> "موافقة ومتابعة"
        "fr" -> "Accepter et continuer"
        else -> "Agree & Continue"
    }

    val disagreeLabel = when (selectedLang) {
        "ar" -> "أرفض وإغلاق التطبيق"
        "fr" -> "Refuser et fermer"
        else -> "Disagree & Close"
    }

    CompositionLocalProvider(LocalLayoutDirection provides dir) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Language selector (shows only EN / FR / AR, defaults to system language)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.4f)),
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("en" to "English", "fr" to "Français", "ar" to "العربية").forEach { (code, label) ->
                        val active = selectedLang == code
                        Surface(
                            onClick = {
                                selectedLang = code
                                userChangedLang = true
                                val chosen = when (code) {
                                    "ar" -> kurei.plait.app.data.AppLanguage.AR
                                    "fr" -> kurei.plait.app.data.AppLanguage.FR
                                    else -> kurei.plait.app.data.AppLanguage.EN
                                }
                                onLanguageSelected(chosen)
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) colors.primary else Color.Transparent,
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) colors.onPrimary else colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(colors.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Gavel,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(30.dp),
                    )
                }

                Spacer(Modifier.height(14.dp))

                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    color = colors.onBackground,
                )

                Spacer(Modifier.height(16.dp))

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = colors.surfaceContainer,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = paragraph1,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurface,
                            lineHeight = 22.sp,
                        )
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.25f))
                        Text(
                            text = paragraph2,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary,
                            lineHeight = 22.sp,
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (checked) colors.primary.copy(alpha = 0.12f) else colors.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (checked) colors.primary.copy(alpha = 0.5f) else colors.outlineVariant.copy(alpha = 0.35f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { checked = !checked },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { checked = it },
                        )
                        Text(
                            text = checkboxLabel,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            lineHeight = 18.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        val chosen = when (selectedLang) {
                            "ar" -> kurei.plait.app.data.AppLanguage.AR
                            "fr" -> kurei.plait.app.data.AppLanguage.FR
                            else -> kurei.plait.app.data.AppLanguage.EN
                        }
                        onAgree(chosen)
                    },
                    enabled = checked,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                ) {
                    Text(agreeLabel, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                }

                OutlinedButton(
                    onClick = onDisagreeAndClose,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.error),
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                ) {
                    Text(disagreeLabel, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                }
            }
        }
    }
}
