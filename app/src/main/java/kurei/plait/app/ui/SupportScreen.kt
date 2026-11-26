package kurei.plait.app.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Coffee
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri

private val KofiCoral = Color(0xFFFF5E5B)
private val WebCyan = Color(0xFF38BDF8)

/**
 * Tracks first app open and shows the Support popup strictly once per lifetime
 * after the user has had PlaiT for 10 days.
 */
object SupportPromptTracker {
    private const val PREFS_NAME = "plait_support_prompt"
    private const val KEY_FIRST_OPEN_MS = "first_open_ms"
    private const val KEY_SHOWN_FOREVER = "support_prompt_shown_v1"
    private const val TEN_DAYS_MS = 10L * 24L * 60L * 60L * 1000L

    fun shouldShowNow(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SHOWN_FOREVER, false)) return false
        val now = System.currentTimeMillis()
        var first = prefs.getLong(KEY_FIRST_OPEN_MS, 0L)
        if (first <= 0L) {
            first = now
            prefs.edit().putLong(KEY_FIRST_OPEN_MS, first).apply()
            return false
        }
        return (now - first) >= TEN_DAYS_MS
    }

    fun markShownForever(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHOWN_FOREVER, true).apply()
    }
}

@Composable
fun SupportTenDayDialog(
    onOpenSupport: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(KofiCoral.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Favorite, contentDescription = null, tint = KofiCoral, modifier = Modifier.size(26.dp))
            }
        },
        title = {
            Text(
                "Enjoying PlaiT?",
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Text(
                "You've been using PlaiT for 10 days! If you're enjoying the app, you can support it on Ko-fi or leave a review for the project page. (This only pops up once.)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        },
        confirmButton = {
            Button(
                onClick = onOpenSupport,
                colors = ButtonDefaults.buttonColors(containerColor = KofiCoral, contentColor = Color.White),
            ) {
                Icon(Icons.Default.Favorite, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Support PlaiT", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Not now")
            }
        },
    )
}

@Composable
fun SupportPage(
    onBack: () -> Unit,
    onOpenFeedback: () -> Unit,
) {
    val ctx = LocalContext.current
    val colors = MaterialTheme.colorScheme
    BackHandler(onBack = onBack)

    fun openUrl(url: String) {
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = colors.onBackground)
            }
            Text("Support PlaiT", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Hero Card
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(KofiCoral.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.Favorite,
                            contentDescription = null,
                            tint = KofiCoral,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Text(
                        "A Note from Kurei",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        "I built this app because I was ragebaited by some other apps, so I hope this one doesn't ragebait you too. I tried my best to put some time into it while studying. I wanted to go further and add more things, but I was afraid I was just hyped and would complicate things for myself in the future — plus, I don't even have the funds to support basic hosting (\$0 on my PayPal since the day I made it).\n\n" +
                            "Anyway, this message was originally written by AI since I'm just a vibe debugger (more accurate than vibe coder, because I know 0 code), but I wanted to at least leave something myself — which is this message.\n\n" +
                            "Anyway, I really appreciate you using my app. It would mean a lot to me if you left a review (it'll be published on my webpage). I'll try my best to keep this app updated and working. If you've got any ideas, just let me know — though I might reply late since I work alone. I talked way too much, I know, but I'll just leave it as is — I mean, if you weren't interested, you wouldn't have reached this point.\n\n" +
                            "Again, glad you're using this app. Kurei was here. See ya!",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Start,
                        lineHeight = 19.sp,
                    )
                }
            }

            // 1. Ko-fi Support Card
            Surface(
                onClick = { openUrl("https://ko-fi.com/kurei1") },
                shape = RoundedCornerShape(20.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, KofiCoral.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(KofiCoral.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Coffee, null, tint = KofiCoral, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Support on Ko-fi", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "Buy me a coffee to help keep PlaiT updated",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        Text("ko-fi.com/kurei1", fontSize = 11.sp, color = KofiCoral, fontWeight = FontWeight.Medium)
                    }
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = KofiCoral, modifier = Modifier.size(18.dp))
                }
            }

            // 2. Project Page & Reviews Card
            Surface(
                onClick = { openUrl("https://kurei.kureiuser.workers.dev/") },
                shape = RoundedCornerShape(20.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, WebCyan.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(WebCyan.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Public, null, tint = WebCyan, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Project Page & Reviews", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "Visit the PlaiT website & see community reviews",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        Text("kurei.kureiuser.workers.dev", fontSize = 11.sp, color = WebCyan, fontWeight = FontWeight.Medium)
                        Text("(LoL I don't even have a domain)", fontSize = 10.5.sp, color = colors.onSurfaceVariant)
                    }
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = WebCyan, modifier = Modifier.size(18.dp))
                }
            }

            // 3. Leave a Review shortcut (goes straight to Feedback screen)
            Surface(
                onClick = onOpenFeedback,
                shape = RoundedCornerShape(20.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.primary.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.RateReview, null, tint = colors.primary, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Write a Review", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Send a Review via Feedback — featured reviews appear on the project page!",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
