package kurei.plait.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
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
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.Share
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
private val ShareEmerald = Color(0xFF10B981)
private val WishPurple = Color(0xFFA855F7)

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

/**
 * Tracks first app open and shows the 3-day Feature Wish popup strictly once per lifetime
 * after the user has had PlaiT for 3 days.
 */
object FeatureWishPromptTracker {
    private const val PREFS_NAME = "plait_support_prompt"
    private const val KEY_FIRST_OPEN_MS = "first_open_ms"
    private const val KEY_SHOWN_FOREVER = "feature_wish_prompt_shown_v1"
    private const val THREE_DAYS_MS = 3L * 24L * 60L * 60L * 1000L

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
        return (now - first) >= THREE_DAYS_MS
    }

    fun markShownForever(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHOWN_FOREVER, true).apply()
    }
}

@Composable
fun FeatureWishThreeDayDialog(
    onSuggestFeature: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(WishPurple.copy(alpha = 0.20f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Lightbulb, contentDescription = null, tint = Color(0xFFD8B4FE), modifier = Modifier.size(26.dp))
            }
        },
        title = {
            Text(
                tr("One quick wish?", "Une petite idée ?", "أمنية سريعة؟"),
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Text(
                tr(
                    "What's one thing you've wished PlaiT had? Share your idea with the developer — we read every suggestion. (This only pops up once.)",
                    "Quelle est la fonctionnalité que vous aimeriez voir dans PlaiT ? Partagez votre idée avec le développeur — chaque suggestion est lue. (Affiché une seule fois.)",
                    "ما الشيء الواحد الذي تمنّيت أن يتوفر في PlaiT؟ شاركنا فكرتك مباشرة — نقرأ كل اقتراح. (تظهر هذه الرسالة مرة واحدة فقط.)",
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        },
        confirmButton = {
            Button(
                onClick = onSuggestFeature,
                colors = ButtonDefaults.buttonColors(containerColor = WishPurple, contentColor = Color.White),
            ) {
                Icon(Icons.Default.Lightbulb, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr("Suggest Feature", "Proposer une idée", "اقترح ميزة"), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("Not now", "Pas maintenant", "ليس الآن"))
            }
        },
    )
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
                tr("Enjoying PlaiT?", "Vous aimez PlaiT ?", "هل تستمتع بـ PlaiT؟"),
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        },
        text = {
            Text(
                tr(
                    "You've been using PlaiT for 10 days! If you're enjoying the app, you can support it on Ko-fi or leave a review for the project page. (This only pops up once.)",
                    "Cela fait 10 jours que vous utilisez PlaiT ! Si l'application vous plaît, vous pouvez la soutenir sur Ko-fi ou laisser un avis pour la page du projet. (Ce message ne s'affiche qu'une seule fois.)",
                    "لقد مرّت 10 أيام على استخدامك لـ PlaiT! إذا أعجبك التطبيق، يمكنك دعمه عبر Ko-fi أو ترك تقييم لصفحة المشروع. (تظهر هذه الرسالة مرة واحدة فقط.)",
                ),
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
                Text(tr("Support PlaiT", "Soutenir PlaiT", "ادعم PlaiT"), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("Not now", "Pas maintenant", "ليس الآن"))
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
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = tr("Back", "Retour", "رجوع"),
                    tint = colors.onBackground,
                )
            }
            Text(
                tr("Support PlaiT", "Soutenir PlaiT", "ادعم PlaiT"),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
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
                        tr("A Note from Kurei", "Un mot de Kurei", "رسالة من Kurei"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        tr(
                            en = "I built this app because I was ragebaited by some other apps, so I hope this one doesn't ragebait you too. I tried my best to put some time into it while studying. I wanted to go further and add more things, but I was afraid I was just hyped and would complicate things for myself in the future — plus, I don't even have the funds to support basic hosting (\$0 on my PayPal since the day I made it).\n\n" +
                                "Anyway, this message was originally written by AI since I'm just a vibe coder, but I wanted to at least leave something myself — which is this message.\n\n" +
                                "Anyway, I really appreciate you using my app. It would mean a lot to me if you left a review (it'll be published on my webpage). I'll try my best to keep this app updated and working. If you've got any ideas, just let me know — though I might reply late since I work alone. I talked way too much, I know, but I'll just leave it as is — I mean, if you weren't interested, you wouldn't have reached this point.\n\n" +
                                "Again, glad you're using this app. Kurei was here. See ya!",
                            fr = "J'ai créé cette appli parce que d'autres applis m'ont carrément ragebait, alors j'espère que celle-ci ne vous fera pas rager à votre tour. J'ai fait de mon mieux pour y consacrer du temps en parallèle de mes études. Je voulais aller plus loin et ajouter plus de choses, mais j'avais peur de juste m'emballer et de me compliquer la vie pour la suite — et en plus, je n'ai même pas le budget pour payer un hébergement de base (0 \$ sur mon PayPal depuis le jour où je l'ai ouvert).\n\n" +
                                "Bref, à la base ce message avait été écrit par une IA vu que je ne suis qu'un vibe coder, mais je tenais au moins à écrire un truc moi-même — c'est-à-dire ce message.\n\n" +
                                "En tout cas, ça me fait vraiment plaisir que vous utilisiez mon appli. Ça compterait énormément pour moi si vous laissiez un avis (il sera publié sur ma page web). Je ferai de mon mieux pour garder l'appli à jour et fonctionnelle. Si vous avez des idées, dites-le-moi — même si je risque de répondre un peu tard vu que je bosse tout seul. J'ai beaucoup trop parlé, je sais, mais je laisse ça tel quel — après tout, si ça ne vous intéressait pas, vous n'auriez pas lu jusqu'ici.\n\n" +
                                "Encore une fois, ravi que vous utilisiez cette appli. Kurei était là. À plus !",
                            ar = "صنعت هذا التطبيق لأن بعض التطبيقات الأخرى استفزّتني بصراحة (ragebait)، فأتمنى ألا يستفزّك هذا التطبيق أنت أيضاً! حاولت قدر المستطاع أن أخصص له بعض الوقت أثناء دراستي. أردت أن أذهب أبعد وأضيف أشياء أكثر، لكنني خشيت أن أكون مجرد متحمس زيادة عن اللزوم وأعقّد الأمور على نفسي مستقبلاً — هذا غير أنني لا أملك حتى تكلفة استضافة بسيطة (رصيدي 0 دولار على PayPal منذ اليوم الذي أنشأته فيه).\n\n" +
                                "على كل حال، كانت هذه الرسالة في الأصل مكتوبة بالذكاء الاصطناعي لأنني مجرد vibe coder، لكنني أردت على الأقل أن أترك شيئاً كتبته بنفسي — وهو هذه الرسالة.\n\n" +
                                "عموماً، أقدّر جداً استخدامك لتطبيقي. سيعني لي الكثير لو تركت تقييماً (سيُنشر على صفحتي في الويب). سأبذل قصارى جهدي لإبقاء التطبيق محدّثاً ويعمل بشكل جيد. وإذا كانت لديك أي أفكار، أخبرني بها فقط — وإن كنت قد أتأخر في الرد لأنني أعمل بمفردي. أعلم أنني أطلت الكلام كثيراً، لكنني سأتركه كما هو — أعني، لو لم تكن مهتماً لما وصلت بالقراءة إلى هنا أصلاً.\n\n" +
                                "مرّة أخرى، سعيد باستخدامك لهذا التطبيق. Kurei مرّ من هنا. أراك لاحقاً!",
                        ),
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
                        Text(
                            tr("Support on Ko-fi", "Soutenir sur Ko-fi", "الدعم عبر Ko-fi"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            tr(
                                "Buy me a coffee to help keep PlaiT updated",
                                "Offrez-moi un café pour aider à maintenir PlaiT à jour",
                                "اشترِ لي قهوة للمساعدة في إبقاء PlaiT محدّثاً",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        Text("ko-fi.com/kurei1", fontSize = 11.sp, color = KofiCoral, fontWeight = FontWeight.Medium)
                    }
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = KofiCoral, modifier = Modifier.size(18.dp))
                }
            }

            // 2. Project Page & Reviews Card
            val appLang = LocalAppLanguage.current
            val projectLangCode = when (appLang) {
                kurei.plait.app.data.AppLanguage.AR -> "ar"
                kurei.plait.app.data.AppLanguage.FR -> "fr"
                else -> "en"
            }
            val projectPageUrl = "https://kurei.kureiuser.workers.dev/project?id=plait&lang=$projectLangCode"
            val directDownloadUrl = "https://github.com/Kurei1/PlaiT/releases/latest"

            fun shareAppWithFriends() {
                val shareText = when (projectLangCode) {
                    "ar" -> "جرّب تطبيق PlaiT — منظم ومشغل قوائم يوتيوب وساوند كلاود مجاني مع تحميل سريع للاستماع بدون إنترنت!\n\n" +
                        "⬇ التحميل المباشر:\n$directDownloadUrl\n\n" +
                        "🌐 صفحة المشروع والتقييمات:\n$projectPageUrl"
                    "fr" -> "Essaie PlaiT — un lecteur et organisateur gratuit de playlists YouTube & SoundCloud avec téléchargement hors ligne ultra-rapide !\n\n" +
                        "⬇ Téléchargement direct :\n$directDownloadUrl\n\n" +
                        "🌐 Page du projet & avis :\n$projectPageUrl"
                    else -> "Check out PlaiT — a free YouTube & SoundCloud playlist organizer, audio player, and fast offline downloader!\n\n" +
                        "⬇ Direct Download:\n$directDownloadUrl\n\n" +
                        "🌐 Project Page & Reviews:\n$projectPageUrl"
                }

                runCatching {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("PlaiT", shareText))
                    Toast.makeText(
                        ctx,
                        trLang(appLang, "Share message copied!", "Message de partage copié !", "تم نسخ رسالة المشاركة!"),
                        Toast.LENGTH_SHORT,
                    ).show()
                }

                runCatching {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "PlaiT — YouTube & SoundCloud Playlist Player")
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    val chooserTitle = trLang(appLang, "Share PlaiT", "Partager PlaiT", "مشاركة PlaiT")
                    ctx.startActivity(Intent.createChooser(sendIntent, chooserTitle))
                }
            }

            Surface(
                onClick = { openUrl(projectPageUrl) },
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
                        Text(
                            tr("Project Page & Reviews", "Page du projet & Avis", "صفحة المشروع والتقييمات"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            tr(
                                "Visit the PlaiT website & see community reviews",
                                "Visitez le site de PlaiT et découvrez les avis de la communauté",
                                "زُر موقع PlaiT واطّلع على تقييمات المجتمع",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                        Text("kurei.kureiuser.workers.dev", fontSize = 11.sp, color = WebCyan, fontWeight = FontWeight.Medium)
                        Text(
                            tr(
                                "(LoL I don't even have a domain)",
                                "(MDR je n'ai même pas de nom de domaine)",
                                "(لول، لا أملك حتى نطاقاً خاصاً)",
                            ),
                            fontSize = 10.5.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = WebCyan, modifier = Modifier.size(18.dp))
                }
            }

            // 3. Share the App with Friends Card
            Surface(
                onClick = { shareAppWithFriends() },
                shape = RoundedCornerShape(20.dp),
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, ShareEmerald.copy(alpha = 0.40f)),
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
                            .background(ShareEmerald.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Share, null, tint = ShareEmerald, modifier = Modifier.size(22.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            tr("Share with Friends", "Partager avec vos amis", "شارك التطبيق مع أصدقائك"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            tr(
                                "Copy & share PlaiT's download link and project page with your friends",
                                "Copiez et partagez le lien de téléchargement et la page du projet",
                                "انسخ وشارك رابط التحميل المباشر وصفحة المشروع مع أصدقائك",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.Default.Share, null, tint = ShareEmerald, modifier = Modifier.size(18.dp))
                }
            }

            // 4. Leave a Review shortcut (goes straight to Feedback screen)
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
                        Text(
                            tr("Write a Review", "Écrire un avis", "اكتب تقييماً"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            tr(
                                "Send a Review via Feedback — featured reviews appear on the project page!",
                                "Envoyez un avis via Support & Avis — les avis sélectionnés s'affichent sur la page du projet !",
                                "أرسل تقييماً عبر صفحة الملاحظات — التقييمات المميزة تظهر في صفحة المشروع!",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
