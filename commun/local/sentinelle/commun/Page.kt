package local.sentinelle.commun

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/** Briques visuelles communes aux deux applications : memes couleurs et memes formes que la page de la camera. */
class Page(private val a: Activity) {
    enum class Ton(val texte: String, val fond: String) { BON("bon", "bon_fond"), ALERTE("alerte", "alerte_fond"), NEUTRE("doux", "creux") }

    private val colonne = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(32)) }
    private var cible: LinearLayout = colonne

    private val defilement = ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(colonne) }
    private val bas = LinearLayout(a).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(6)); setBackgroundColor(couleur("carte")); visibility = View.GONE }

    init {
        a.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true
            addView(defilement, LinearLayout.LayoutParams(-1, 0, 1f)); addView(bas, LinearLayout.LayoutParams(-1, -2))
        })
    }

    /** Barre du bas : [onglets] = nom et icone. Retiree par [vider]. */
    fun barre(onglets: List<Pair<String, Int>>, actif: Int, action: (Int) -> Unit) {
        bas.removeAllViews(); bas.visibility = View.VISIBLE
        onglets.forEachIndexed { n, (nom, dessin) ->
            val teinte = if (n == actif) "action" else "doux"
            bas.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; minimumHeight = dp(56); isFocusable = true; isSelected = n == actif
                background = RippleDrawable(ColorStateList.valueOf(couleur("action") and 0xffffff or 0x22000000), null, forme("texte", 12))
                addView(ImageView(a).apply {
                    setImageResource(dessin); setColorFilter(couleur(teinte)); setPadding(dp(16), dp(2), dp(16), dp(2)); if (n == actif) background = forme("voile", 99)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-2, -2))
                addView(brut(nom, 12f, teinte, true).apply { maxLines = 1 }, LinearLayout.LayoutParams(-2, -2))
                setOnClickListener { action(n) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    private fun dp(n: Int) = (n * a.resources.displayMetrics.density).toInt()
    private fun id(nom: String, genre: String) = a.resources.getIdentifier(nom, genre, a.packageName)
    private fun couleur(nom: String) = a.getColor(id(nom, "color"))
    private fun forme(nom: String, rayon: Int) = GradientDrawable().apply { setColor(couleur(nom)); cornerRadius = dp(rayon).toFloat() }
    private fun <V : View> poser(v: V, haut: Int = 0, largeur: Int = ViewGroup.LayoutParams.MATCH_PARENT): V {
        cible.addView(v, LinearLayout.LayoutParams(largeur, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(haut) })
        return v
    }

    fun vider() { bas.visibility = View.GONE; colonne.removeAllViews(); cible = colonne }
    /** Nouvelle page : la lecture reprend au debut. */
    fun haut() = defilement.post { defilement.scrollTo(0, 0) }

    fun entete(titre: String, detail: String) {
        val l = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(12), dp(4), dp(18)) }
        l.addView(ImageView(a).apply {
            setImageResource(id("dessin", "drawable")); background = forme("fond_logo", 16); scaleType = ImageView.ScaleType.MATRIX
            // Le dessin de l'icone a une grande marge : on l'agrandit pour remplir la vignette.
            imageMatrix = Matrix().apply { setScale(.76f, .76f); postTranslate(dp(-15).toFloat(), dp(-15).toFloat()) }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; clipToOutline = true
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, 0, 0) }
        t.addView(brut(titre, 24f, "texte", true).apply { isAccessibilityHeading = true })
        t.addView(brut(detail, 14f, "doux"))
        l.addView(t)
        colonne.addView(l)
    }

    /** Ouvre un bloc : tout ce qui suit s'y range, jusqu'au bloc suivant. */
    fun carte(titre: String? = null): View {
        cible = colonne
        cible = poser(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; background = forme("carte", 22); setPadding(dp(20), dp(18), dp(20), dp(20)) }, 12)
        if (titre != null) poser(brut(titre, 17f, "texte", true).apply { isAccessibilityHeading = true })
        return cible
    }

    /** Barre d'avancement, de 0 a 100. */
    fun avancement() = poser(ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100; minimumHeight = dp(12)
        progressTintList = ColorStateList.valueOf(couleur("action")); indeterminateTintList = progressTintList; progressBackgroundTintList = progressTintList
    }, 10)

    private fun brut(t: String, taille: Float, teinte: String, gras: Boolean = false) = TextView(a).apply {
        text = t; textSize = taille; setTextColor(couleur(teinte)); setLineSpacing(0f, 1.12f)
        if (gras) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** Un texte vide ne prend pas de place ; il reapparait des qu'il est rempli. */
    fun texte(t: String) = poser(brut(t, 15f, "doux"), 6).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = if (t.isEmpty()) View.GONE else View.VISIBLE
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE }
            override fun afterTextChanged(s: Editable?) {}
        })
    }
    fun fort(t: String, taille: Float = 20f) = poser(brut(t, taille, "texte", true).apply { setTextIsSelectable(true) }, 8)
    /** QR code : toujours sur fond blanc, meme en mode sombre. */
    fun qr(texte: String, description: String) = poser(ImageView(a).apply {
        setImageBitmap(QrCode.dessiner(texte, 1000)); adjustViewBounds = true; contentDescription = description
    }, 12)

    /** Un releve : son nom, puis sa valeur juste en dessous. */
    fun mesure(nom: String, valeur: String) { poser(brut(nom, 14f, "doux"), 14); poser(brut(valeur, 16f, "texte", true).apply { setTextIsSelectable(true) }, 1) }
    fun code(t: String) = poser(brut(t, 13f, "doux").apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }, 8)

    fun pastille(t: String, ton: Ton) = poser(brut(t, 14f, ton.texte, true).apply { setPadding(dp(12), dp(6), dp(12), dp(6)); teinter(this, t, ton) }, 6, ViewGroup.LayoutParams.WRAP_CONTENT)
    fun teinter(v: TextView, t: String, ton: Ton) { v.text = t; v.setTextColor(couleur(ton.texte)); v.background = forme(ton.fond, 99) }

    /** Texte precede d'un dessin et suivi d'un autre (0 : aucun). Le texte dit deja tout : les dessins ne sont pas lus. */
    fun imager(v: TextView, t: String, avant: Int, apres: Int, alerte: Boolean) {
        val teinte = couleur(if (alerte) "danger" else "doux")
        fun dessin(n: Int) = if (n == 0) null else a.getDrawable(n)!!.mutate().apply { setTint(teinte); setBounds(0, 0, dp(20), dp(20)) }
        v.layoutParams = v.layoutParams.apply { width = ViewGroup.LayoutParams.WRAP_CONTENT }
        v.text = t; v.setTextColor(teinte); v.compoundDrawablePadding = dp(6); v.gravity = Gravity.CENTER_VERTICAL
        v.setCompoundDrawablesRelative(dessin(avant), null, dessin(apres), null)
    }

    private fun bouton(t: String, encre: String, fond: String?, action: (Button) -> Unit) = Button(a).apply {
        text = t; isAllCaps = false; textSize = 16f; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val c = couleur(encre)
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(c and 0xffffff or 0x66000000, c)))
        background = RippleDrawable(ColorStateList.valueOf(c and 0xffffff or 0x33000000), fond?.let { forme(it, 16) }, forme("texte", 16))
        stateListAnimator = null; minHeight = dp(52); setPadding(dp(16), dp(12), dp(16), dp(12))
        setOnClickListener { action(this) }
    }

    fun principal(t: String, action: (Button) -> Unit) = poser(bouton(t, "sur_action", "action", action), 14)
    fun second(t: String, action: (Button) -> Unit) = poser(bouton(t, "action", "voile", action), 10)
    /** Vues d'une meme page, cote a cote : celle qui est affichee est pleine. */
    fun vues(noms: List<String>, actuelle: Int, action: (Int) -> Unit) {
        val l = LinearLayout(a)
        noms.forEachIndexed { n, nom ->
            l.addView(bouton(nom, if (n == actuelle) "sur_action" else "action", if (n == actuelle) "action" else "voile") { if (n != actuelle) action(n) }.apply { isSelected = n == actuelle },
                LinearLayout.LayoutParams(0, -1, 1f).apply { if (n > 0) marginStart = dp(10) })
        }
        poser(l, 14)
    }
    /** Deux boutons de meme importance, cote a cote. */
    fun paire(t1: String, a1: () -> Unit, t2: String, a2: () -> Unit) {
        val l = LinearLayout(a)
        l.addView(bouton(t1, "sur_action", "action") { a1() }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(10) })
        l.addView(bouton(t2, "action", "voile") { a2() }, LinearLayout.LayoutParams(0, -1, 1f))
        poser(l, 14)
    }
    fun discret(t: String, danger: Boolean = false, action: (Button) -> Unit) = poser(bouton(t, if (danger) "danger" else "action", null, action), 6)

    /** Une ligne a toucher : photo a gauche, puis titre et detail. Rend l'emplacement de la photo, ou null sans photo. */
    fun ligne(titre: String, detail: String, photo: Boolean, action: () -> Unit): ImageView? {
        val l = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56); setPadding(0, dp(6), 0, dp(6))
            background = RippleDrawable(ColorStateList.valueOf(couleur("texte") and 0xffffff or 0x22000000), null, forme("texte", 12))
            isFocusable = true; setOnClickListener { action() }
        }
        val image = if (photo) ImageView(a).apply {
            background = forme("creux", 12); clipToOutline = true; scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        } else null
        if (image != null) l.addView(image, LinearLayout.LayoutParams(dp(112), dp(84)).apply { marginEnd = dp(14) })
        l.addView(LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(brut(titre, 16f, "texte", true)); addView(brut(detail, 14f, "doux")) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        poser(l, 6)
        return image
    }

    /** Choix dans une liste. [action] n'est appelee que si l'utilisateur change de choix. */
    fun choix(titre: String, choix: List<String>, actuel: Int, action: (Int) -> Unit) =
        second("$titre : ${choix[actuel]}") {
            android.app.AlertDialog.Builder(a).setTitle(titre).setSingleChoiceItems(choix.toTypedArray(), actuel) { d, n -> d.dismiss(); if (n != actuel) action(n) }
                .setNegativeButton("Annuler", null).show()
        }

    fun champ(titre: String, exemple: String, type: Int): EditText {
        val etiquette = poser(brut(titre, 14f, "texte", true), 16)
        return poser(EditText(a).apply {
            id = View.generateViewId(); etiquette.labelFor = id
            hint = exemple; inputType = InputType.TYPE_CLASS_TEXT or type; isSaveEnabled = false; textSize = 16f
            setTextColor(couleur("texte")); setHintTextColor(couleur("doux")); background = forme("creux", 14); setPadding(dp(16), dp(14), dp(16), dp(14))
        }, 6)
    }
}
