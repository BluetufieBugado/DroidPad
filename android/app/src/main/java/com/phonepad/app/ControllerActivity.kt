package com.phonepad.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Tela do controle: horizontal, cheia, 2 analógicos + botões, com modo edição e perfis por jogo. */
class ControllerActivity : AppCompatActivity() {

    /** Cada elemento da tela é independente: posição e tamanho próprios (chave = nome do id). */
    private val elementIds = listOf(
        R.id.btnLT, R.id.btnLB, R.id.btnRB, R.id.btnRT,
        R.id.btnBack, R.id.btnStart, R.id.btnDisconnect,
        R.id.joyLeft, R.id.btnL3, R.id.joyRight, R.id.btnR3,
        R.id.btnX, R.id.btnY, R.id.btnA, R.id.btnB,
        R.id.dpad,
        R.id.btnM1, R.id.btnM2, R.id.btnM3, R.id.btnM4
    )
    /** Grupos do XML: só montam o layout padrão. Na inicialização cada filho é solto na raiz. */
    private val groupIds = mapOf(
        "blockLB" to R.id.blockLB, "blockRB" to R.id.blockRB, "blockSys" to R.id.blockSys,
        "blockStickL" to R.id.blockStickL, "blockStickR" to R.id.blockStickR,
        "blockFace" to R.id.blockFace, "blockDpad" to R.id.blockDpad, "blockMacro" to R.id.blockMacro
    )
    /** Só os Buttons (o D-pad agora é um DPadView próprio). */
    private val gameplayBtnIds = listOf(
        R.id.btnA, R.id.btnB, R.id.btnX, R.id.btnY,
        R.id.btnLB, R.id.btnRB, R.id.btnBack, R.id.btnStart,
        R.id.btnL3, R.id.btnR3,
        R.id.btnLT, R.id.btnRT, R.id.btnDisconnect,
        R.id.btnM1, R.id.btnM2, R.id.btnM3, R.id.btnM4
    )

    private var editMode = false
    private var selected: View? = null
    /** Elementos ocultados pelo usuário (👁). Única fonte da verdade da visibilidade. */
    private val userHidden = mutableSetOf<String>()
    /** true depois que os botões foram soltos dos grupos e as posições viraram absolutas. */
    private var layoutReady = false
    /** Moldura (px) de cada grupo do layout padrão: serve p/ migrar perfis antigos. */
    private val groupFrames = mutableMapOf<String, RectF>()
    /** Elemento -> grupo de origem (ex: "btnA" -> "blockFace"). */
    private val groupOf = mutableMapOf<String, String>()
    /** Bits do protocolo segurados agora pelo D-pad (10..13). */
    private var dpadBits = 0
    /** Ponto de partida do arrasto de cada elemento (permite arrastar 2 ao mesmo tempo, 1 por dedo). */
    private val dragOffsets = HashMap<View, FloatArray>()
    private lateinit var root: FrameLayout
    private lateinit var profileAdapter: ArrayAdapter<String>
    private val defaults = mutableMapOf<String, ControllerProfileStore.Block>()
    private var currentSkin: Skin = Skins.XBOX
    /** Modo do analógico: false = joystick fixo, true = área flutuante (dedo onde tocar vira origem). */
    private var floatL = false
    private var floatR = false

    // ---------- motor de saídas (botões físicos + macros dividem as mesmas saídas) ----------
    // Contadores p/ o mesmo botão poder estar preso pelo dedo E por um macro ao mesmo tempo:
    // a saída só desliga quando todo mundo soltar.
    private val bitRefs = IntArray(14)
    private var ltRefs = 0
    private var rtRefs = 0
    /** Direções de analógico impostas por macros segurados (id macro -> direção). Último vence. */
    private val stickLDrivers = LinkedHashMap<String, Pair<Float, Float>>()
    private val stickRDrivers = LinkedHashMap<String, Pair<Float, Float>>()
    /** Posição dos dedos nos analógicos (quando o macro solta, o dedo — se ainda lá — reassume). */
    private var fingerL = 0f to 0f
    private var fingerR = 0f to 0f

    private fun outPacket(): GamepadPacket = Session.packet

    private fun pressBits(bits: Int) {
        for (b in 0..13) if (bits and (1 shl b) != 0) bitRefs[b]++
        syncBtn()
    }

    private fun releaseBits(bits: Int) {
        for (b in 0..13) if (bits and (1 shl b) != 0) bitRefs[b] = (bitRefs[b] - 1).coerceAtLeast(0)
        syncBtn()
    }

    private fun syncBtn() {
        var v = 0
        for (b in 0..13) if (bitRefs[b] > 0) v = v or (1 shl b)
        outPacket().btn = v
    }

    private fun pressLt() { ltRefs++; syncTriggers() }
    private fun releaseLt() { ltRefs = (ltRefs - 1).coerceAtLeast(0); syncTriggers() }
    private fun pressRt() { rtRefs++; syncTriggers() }
    private fun releaseRt() { rtRefs = (rtRefs - 1).coerceAtLeast(0); syncTriggers() }

    private fun syncTriggers() {
        val p = outPacket()
        p.lt = if (ltRefs > 0) 1f else 0f
        p.rt = if (rtRefs > 0) 1f else 0f
    }

    private fun syncStickL() {
        val p = outPacket()
        val d = stickLDrivers.values.lastOrNull()
        if (d != null) { p.lx = d.first; p.ly = d.second }
        else { p.lx = fingerL.first; p.ly = fingerL.second }
    }

    private fun syncStickR() {
        val p = outPacket()
        val d = stickRDrivers.values.lastOrNull()
        if (d != null) { p.rx = d.first; p.ry = d.second }
        else { p.rx = fingerR.first; p.ry = fingerR.second }
    }

    // ---------- macros ----------
    private val macroKeys = listOf("m1", "m2", "m3", "m4")
    private val macroBtnIds = listOf(R.id.btnM1, R.id.btnM2, R.id.btnM3, R.id.btnM4)
    private var macros: Map<String, MacroDef> = emptyMap()

    private fun elementViews(): List<View> = elementIds.map { findViewById<View>(it) }

    /** Elementos que o usuário pode ocultar (tudo menos Desconectar). */
    private fun toggleableViews(): List<View> =
        elementIds.filter { it != R.id.btnDisconnect }.map { findViewById<View>(it) }

    private fun keyOf(v: View): String? = try {
        if (v.id == View.NO_ID) null else resources.getResourceEntryName(v.id)
    } catch (_: Exception) { null }

    private fun hiddenKeys(): Set<String> = userHidden.toSet()

    private val macroViewKeys = listOf("btnM1", "btnM2", "btnM3", "btnM4")

    /** Regra única de visibilidade: ocultado pelo usuário, analógico em modo área, macro vazio. */
    private fun shouldShow(key: String): Boolean {
        if (key == "btnDisconnect") return true
        if (key == "joyLeft" && floatL) return false
        if (key == "joyRight" && floatR) return false
        if (key in userHidden) return false
        val mi = macroViewKeys.indexOf(key)
        if (mi >= 0) {
            val m = macros[macroKeys[mi]] ?: MacroDef()
            return editMode || !m.isEmpty()
        }
        return true
    }

    private fun refreshVisibility() {
        for (v in elementViews()) {
            val key = keyOf(v) ?: continue
            v.visibility = if (shouldShow(key)) View.VISIBLE else View.GONE
        }
        if (layoutReady) updateTopExclude()
    }

    private fun showAll() {
        userHidden.clear()
        refreshVisibility()
    }

    @SuppressLint("ClickableViewAccessibility")
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_controller)

        root = findViewById(R.id.rootController)
        root.alpha = 0f // some até initLayout() terminar; evita um frame com posições erradas
        applySkin(Skins.byId(
            getSharedPreferences("phonepad_ui", MODE_PRIVATE).getString("skin", "xbox") ?: "xbox"
        ))

        val joyL = findViewById<JoystickView>(R.id.joyLeft)
        val joyR = findViewById<JoystickView>(R.id.joyRight)
        joyL.onMove = { x, y -> fingerL = x to y; syncStickL() }
        joyR.onMove = { x, y -> fingerR = x to y; syncStickR() }
        joyL.onPress = { buzz() }
        joyR.onPress = { buzz() }
        bindTouch(joyL) { false }
        bindTouch(joyR) { false }

        val areaL = findViewById<FloatingStickArea>(R.id.floatLeft)
        val areaR = findViewById<FloatingStickArea>(R.id.floatRight)
        areaL.side = FloatingStickArea.LEFT
        areaR.side = FloatingStickArea.RIGHT
        areaL.onMove = { x, y -> fingerL = x to y; syncStickL() }
        areaR.onMove = { x, y -> fingerR = x to y; syncStickR() }
        areaL.onPress = { buzz() }
        areaR.onPress = { buzz() }
        fun holdBtn(id: Int, bit: Int) {
            val b = findViewById<Button>(id)
            bindTouch(b) { e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { pressBits(1 shl bit); b.isPressed = true; buzz(); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { releaseBits(1 shl bit); b.isPressed = false; true }
                    else -> false
                }
            }
        }
        holdBtn(R.id.btnA, 0); holdBtn(R.id.btnB, 1); holdBtn(R.id.btnX, 2); holdBtn(R.id.btnY, 3)
        holdBtn(R.id.btnLB, 4); holdBtn(R.id.btnRB, 5)
        holdBtn(R.id.btnBack, 6); holdBtn(R.id.btnStart, 7)
        holdBtn(R.id.btnL3, 8); holdBtn(R.id.btnR3, 9)

        // D-pad em cruz: o dedo desliza entre as direções (incl. diagonais) sem soltar.
        val dpad = findViewById<DPadView>(R.id.dpad)
        bindTouch(dpad) { false }
        dpad.onDirection = { mask ->
            var bits = 0
            if (mask and DPadView.UP != 0) bits = bits or (1 shl 10)
            if (mask and DPadView.DOWN != 0) bits = bits or (1 shl 11)
            if (mask and DPadView.LEFT != 0) bits = bits or (1 shl 12)
            if (mask and DPadView.RIGHT != 0) bits = bits or (1 shl 13)
            val toRelease = dpadBits and bits.inv()
            val toPress = bits and dpadBits.inv()
            if (toRelease != 0) releaseBits(toRelease)
            if (toPress != 0) { pressBits(toPress); buzz() }
            dpadBits = bits
        }

        fun trigger(id: Int, press: () -> Unit, release: () -> Unit) {
            val b = findViewById<Button>(id)
            bindTouch(b) { e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { press(); b.isPressed = true; buzz(); true }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { release(); b.isPressed = false; true }
                    else -> false
                }
            }
        }
        trigger(R.id.btnLT, ::pressLt, ::releaseLt)
        trigger(R.id.btnRT, ::pressRt, ::releaseRt)

        for (i in macroBtnIds.indices) wireMacroButton(macroBtnIds[i], macroKeys[i])

        val btnDisc = findViewById<Button>(R.id.btnDisconnect)
        bindTouch(btnDisc) { false }
        btnDisc.setOnClickListener {
            if (editMode) return@setOnClickListener
            Session.stop()
            finish()
        }

        // ---- modo edição ----
        findViewById<Button>(R.id.btnEdit).setOnClickListener { setEditMode(!editMode) }
        findViewById<Button>(R.id.btnDone).setOnClickListener { setEditMode(false) }
        findViewById<Button>(R.id.btnBigger).setOnClickListener { resizeSelected(0.15f) }
        findViewById<Button>(R.id.btnSmaller).setOnClickListener { resizeSelected(-0.15f) }
        findViewById<Button>(R.id.btnSaveProfile).setOnClickListener { askSaveProfile() }
        findViewById<Button>(R.id.btnDelProfile).setOnClickListener { deleteSelectedProfile() }
        findViewById<Button>(R.id.btnResetLayout).setOnClickListener {
            if (defaults.isNotEmpty()) {
                applyProfile(ControllerProfileStore.Profile(defaults, emptySet(), currentSkin.id))
                select(null)
                Toast.makeText(this, R.string.layout_reset, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.btnShowAll).setOnClickListener {
            showVisibilityMenu()
        }
        findViewById<Button>(R.id.btnStickMode).setOnClickListener {
            showStickModeDialog()
        }
        findViewById<Button>(R.id.btnMacros).setOnClickListener {
            showMacroList()
        }
        findViewById<Button>(R.id.btnSkin).setOnClickListener {
            showSkinPicker()
        }
        findViewById<Button>(R.id.btnVib).setOnClickListener {
            cycleVib()
        }
        updateVibLabel()
        attachPanelDrag(findViewById(R.id.editHandle), findViewById(R.id.editBar))

        profileAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, mutableListOf(getString(R.string.profiles_hint)))
        profileAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        val sp = findViewById<Spinner>(R.id.spProfiles)
        sp.adapter = profileAdapter
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos <= 0) return
                val name = profileAdapter.getItem(pos) ?: return
                ControllerProfileStore.load(this@ControllerActivity, name)?.let {
                    applyProfile(it)
                    ControllerProfileStore.setLast(this@ControllerActivity, name)
                    Toast.makeText(this@ControllerActivity, getString(R.string.profile_loaded, name), Toast.LENGTH_SHORT).show()
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        refreshProfiles()

        // Depois do 1º layout: solta os botões, guarda o padrão e aplica o perfil salvo.
        root.post { initLayout() }
    }

    // ---------- layout: elementos independentes ----------

    /**
     * Roda 1x, depois do 1º layout. Solta cada botão do seu grupo (posição absoluta, sem âncora),
     * guarda o layout padrão e aplica o último perfil. Sem âncora, a posição não "escorrega"
     * quando as barras do sistema somem e a tela muda de tamanho.
     */
    private fun initLayout(attempt: Int = 0) {
        if (root.width <= 0 || root.height <= 0) {
            if (attempt < 20) root.postDelayed({ initLayout(attempt + 1) }, 50)
            else root.alpha = 1f
            return
        }
        explodeGroups()
        val w = root.width.toFloat()
        val h = root.height.toFloat()
        for (v in elementViews()) {
            val key = keyOf(v) ?: continue
            defaults[key] = ControllerProfileStore.Block(v.translationX / w, v.translationY / h, 1f)
        }
        layoutReady = true
        root.addOnLayoutChangeListener { _, l, t, r, b, oL, oT, oR, oB ->
            onRootResized(r - l, b - t, oR - oL, oB - oT)
        }

        val uiPrefs = getSharedPreferences("phonepad_ui", MODE_PRIVATE)
        applyStickMode(uiPrefs.getBoolean("floatL", false), uiPrefs.getBoolean("floatR", false))
        applyMacrosToUi()
        ControllerProfileStore.last(this)?.let { name ->
            ControllerProfileStore.load(this, name)?.let { applyProfile(it) }
        }
        updateTopExclude()
        root.alpha = 1f
    }

    private fun collectMembers(g: ViewGroup, ids: Set<Int>, out: MutableList<View>) {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c.id in ids) out.add(c)
            else if (c is ViewGroup) collectMembers(c, ids, out)
        }
    }

    /**
     * Tira cada botão do grupo do XML e põe direto na raiz (gravity TOP|LEFT, sem margem; LEFT e não START, p/ não espelhar em idiomas RTL), com a
     * posição em translationX/Y. O visual padrão fica idêntico ao que o XML descreve, e a moldura
     * de cada grupo é guardada p/ migrar perfis salvos na versão com blocos.
     */
    private fun explodeGroups() {
        val ids = elementIds.toSet()
        val rootLoc = IntArray(2)
        root.getLocationInWindow(rootLoc)
        for ((gKey, gId) in groupIds) {
            val g = findViewById<ViewGroup>(gId) ?: continue
            groupFrames[gKey] = RectF(g.x, g.y, g.x + g.width, g.y + g.height)
            val members = mutableListOf<View>()
            collectMembers(g, ids, members)
            // posições absolutas ANTES de mexer em qualquer coisa
            val abs = members.map { m ->
                val a = IntArray(2)
                m.getLocationInWindow(a)
                (a[0] - rootLoc[0]).toFloat() to (a[1] - rootLoc[1]).toFloat()
            }
            var idx = root.indexOfChild(g)
            for ((i, m) in members.withIndex()) {
                val lw = m.layoutParams.width
                val lh = m.layoutParams.height
                (m.parent as ViewGroup).removeView(m)
                val lp = FrameLayout.LayoutParams(lw, lh, Gravity.TOP or Gravity.LEFT)
                root.addView(m, idx++, lp)
                m.translationX = abs[i].first
                m.translationY = abs[i].second
                keyOf(m)?.let { groupOf[it] = gKey }
            }
            root.removeView(g)
        }
    }

    /** A tela mudou de tamanho (ex: barras do sistema sumiram): mantém cada elemento na mesma proporção. */
    private fun onRootResized(nw: Int, nh: Int, ow: Int, oh: Int) {
        if (!layoutReady || ow <= 0 || oh <= 0 || nw <= 0 || nh <= 0) return
        if (nw == ow && nh == oh) return
        val fx = nw.toFloat() / ow
        val fy = nh.toFloat() / oh
        for (v in elementViews()) placeClamped(v, v.translationX * fx, v.translationY * fy)
        updateTopExclude()
    }

    // Limites que consideram a escala (ela cresce a partir do centro do elemento).
    private fun clampX(v: View, x: Float): Float {
        val s = v.scaleX
        val w = v.width.toFloat()
        val lo = -w * (1f - s) / 2f
        val hi = root.width - w * (1f + s) / 2f
        return x.coerceIn(lo, maxOf(lo, hi))
    }

    private fun clampY(v: View, y: Float): Float {
        val s = v.scaleY
        val h = v.height.toFloat()
        val lo = -h * (1f - s) / 2f
        val hi = root.height - h * (1f + s) / 2f
        return y.coerceIn(lo, maxOf(lo, hi))
    }

    private fun placeClamped(v: View, x: Float, y: Float) {
        v.translationX = clampX(v, x)
        v.translationY = clampY(v, y)
    }

    // ---------- edição ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun setEditMode(on: Boolean) {
        if (on == editMode) return
        editMode = on
        val bar = findViewById<View>(R.id.editBar)
        if (on) {
            bar.visibility = View.VISIBLE
            findViewById<JoystickView>(R.id.joyLeft).inputEnabled = false
            findViewById<JoystickView>(R.id.joyRight).inputEnabled = false
            findViewById<DPadView>(R.id.dpad).inputEnabled = false
            findViewById<FloatingStickArea>(R.id.floatLeft).apply { inputEnabled = false; invalidate() }
            findViewById<FloatingStickArea>(R.id.floatRight).apply { inputEnabled = false; invalidate() }
            // Tela cheia de verdade: nada é deslocado. O painel flutuante volta p/
            // a última posição (ou o centro, na 1ª vez) sem cobrir os elementos à toa.
            bar.post { placePanel(false) }
            // Macros aparecem p/ poder posicionar, mesmo vazios.
            applyMacrosToUi()
            Toast.makeText(this, R.string.edit_hint, Toast.LENGTH_LONG).show()
        } else {
            bar.visibility = View.GONE
            findViewById<JoystickView>(R.id.joyLeft).inputEnabled = true
            findViewById<JoystickView>(R.id.joyRight).inputEnabled = true
            findViewById<DPadView>(R.id.dpad).inputEnabled = true
            findViewById<FloatingStickArea>(R.id.floatLeft).apply { inputEnabled = true; invalidate() }
            findViewById<FloatingStickArea>(R.id.floatRight).apply { inputEnabled = true; invalidate() }
            updateTopExclude()
            // Restaura o modo fixo/área: o fixo de um lado flutuante continua escondido no jogo.
            applyStickMode(floatL, floatR)
            // Macros vazios somem do jogo.
            applyMacrosToUi()
            select(null)
        }
    }

    /** Realce do elemento selecionado: usa o foreground p/ não apagar o fundo (skin) do botão. */
    private fun select(v: View?) {
        selected?.foreground = null
        selected = v
        v?.foreground = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f
            setColor(0x5533B5E5)
            setStroke(4, 0xFF33B5E5.toInt())
        }
    }

    /** No jogo roda [play]; no modo edição o toque vira arrasto do próprio elemento. */
    @SuppressLint("ClickableViewAccessibility")
    private fun bindTouch(v: View, play: (MotionEvent) -> Boolean) {
        v.setOnTouchListener { view, e -> if (editMode) dragTouch(view, e) else play(e) }
    }

    private fun dragTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                select(v)
                dragOffsets[v] = floatArrayOf(v.translationX - e.rawX, v.translationY - e.rawY)
            }
            MotionEvent.ACTION_MOVE -> {
                val off = dragOffsets[v] ?: return true
                placeClamped(v, e.rawX + off[0], e.rawY + off[1])
            }
        }
        return true
    }

    /** Arrasto do painel flutuante pela alça ✥. Posição salva em fração da tela. */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachPanelDrag(handle: View, panel: View) {
        var offX = 0f
        var offY = 0f
        handle.setOnTouchListener { _, e ->
            if (!editMode) return@setOnTouchListener false
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    select(null)
                    offX = panel.x - e.rawX
                    offY = panel.y - e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxX = (root.width - panel.width).coerceAtLeast(0).toFloat()
                    val maxY = (root.height - panel.height).coerceAtLeast(0).toFloat()
                    panel.x = (e.rawX + offX).coerceIn(0f, maxX)
                    panel.y = (e.rawY + offY).coerceIn(0f, maxY)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val w = root.width.takeIf { it > 0 } ?: return@setOnTouchListener true
                    val h = root.height.takeIf { it > 0 } ?: return@setOnTouchListener true
                    getSharedPreferences("phonepad_ui", MODE_PRIVATE).edit()
                        .putFloat("panelX", panel.x / w)
                        .putFloat("panelY", panel.y / h)
                        .apply()
                    true
                }
                else -> true
            }
        }
    }

    /**
     * Posiciona o painel: última posição salva, ou centro na 1ª vez.
     * [clampOnly] = true só traz p/ dentro da tela (ex: após girar o celular).
     */
    private fun placePanel(clampOnly: Boolean) {
        val panel = findViewById<View>(R.id.editBar)
        val w = root.width.takeIf { it > 0 } ?: return
        val h = root.height.takeIf { it > 0 } ?: return
        val prefs = getSharedPreferences("phonepad_ui", MODE_PRIVATE)
        if (!clampOnly && prefs.contains("panelX")) {
            panel.x = (prefs.getFloat("panelX", 0.5f) * w)
                .coerceIn(0f, (w - panel.width).coerceAtLeast(0).toFloat())
            panel.y = (prefs.getFloat("panelY", 0.5f) * h)
                .coerceIn(0f, (h - panel.height).coerceAtLeast(0).toFloat())
        } else if (!clampOnly) {
            panel.x = ((w - panel.width) / 2f).coerceAtLeast(0f)
            panel.y = ((h - panel.height) / 2f).coerceAtLeast(0f)
        } else {
            panel.x = panel.x.coerceIn(0f, (w - panel.width).coerceAtLeast(0).toFloat())
            panel.y = panel.y.coerceIn(0f, (h - panel.height).coerceAtLeast(0).toFloat())
        }
    }

    // ---------- vibração ----------

    /** Nível 0=desligada, 1=fraca, 2=média, 3=forte. Global do aparelho. */
    private fun vibLevel(): Int =
        getSharedPreferences("phonepad_ui", MODE_PRIVATE).getInt("vib", 2)

    /** Pulso curto ao pressionar botão/stick. minSdk 26: VibrationEffect direto. */
    private fun buzz() {
        val level = vibLevel()
        if (level <= 0) return
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (!v.hasVibrator()) return
        val ms = longArrayOf(0L, 15L, 30L, 60L)[level.coerceIn(0, 3)]
        val amp = intArrayOf(0, 90, 170, 255)[level.coerceIn(0, 3)]
        v.vibrate(VibrationEffect.createOneShot(ms, amp))
    }

    private fun vibName(level: Int): String = when (level) {
        1 -> getString(R.string.vib_weak)
        2 -> getString(R.string.vib_medium)
        3 -> getString(R.string.vib_strong)
        else -> getString(R.string.vib_off)
    }

    /** Botão 📳: alterna desligada → fraca → média → forte, com preview na hora. */
    private fun cycleVib() {
        val next = (vibLevel() + 1) % 4
        getSharedPreferences("phonepad_ui", MODE_PRIVATE).edit().putInt("vib", next).apply()
        updateVibLabel()
        buzz()
        Toast.makeText(this, getString(R.string.vib_set, vibName(next)), Toast.LENGTH_SHORT).show()
    }

    private fun updateVibLabel() {
        // Símbolo + nível atual, ex: "📳✓" desligada vs com intensidade.
        val label = when (vibLevel()) {
            0 -> "📳✕"
            1 -> "📳·"
            2 -> "📳:"
            else -> "📳!"
        }
        findViewById<Button>(R.id.btnVib).text = label
    }

    /** Nome amigável p/ o menu de visibilidade. */
    private fun macroPretty(i: Int): String {
        val m = macros[macroKeys[i]] ?: MacroDef()
        val t = if (m.name.isBlank()) "M${i + 1}" else m.name
        return getString(R.string.macro_item, t)
    }

    private fun prettyName(v: View): String = when (keyOf(v)) {
        "btnA" -> "A"
        "btnB" -> "B"
        "btnX" -> "X"
        "btnY" -> "Y"
        "btnLB" -> "LB"
        "btnRB" -> "RB"
        "btnLT" -> "LT"
        "btnRT" -> "RT"
        "btnBack" -> "Back"
        "btnStart" -> "Start"
        "btnL3" -> "L3"
        "btnR3" -> "R3"
        "dpad" -> "D-pad"
        "btnUp" -> "D-pad ↑"
        "btnDown" -> "D-pad ↓"
        "btnLeft" -> "D-pad ←"
        "btnRight" -> "D-pad →"
        "joyLeft" -> getString(R.string.el_left_stick)
        "joyRight" -> getString(R.string.el_right_stick)
        "btnM1" -> macroPretty(0)
        "btnM2" -> macroPretty(1)
        "btnM3" -> macroPretty(2)
        "btnM4" -> macroPretty(3)
        else -> keyOf(v) ?: "?"
    }

    /** Menu flutuante: marca/desmarca o que aparece. Preview ao vivo. */
    private fun showVisibilityMenu() {
        // O joystick fixo de um lado em modo área não existe na tela: some da lista.
        val views = toggleableViews().filterNot {
            (it.id == R.id.joyLeft && floatL) || (it.id == R.id.joyRight && floatR)
        }
        val labels = views.map { prettyName(it) }.toTypedArray()
        val checked = views.map { keyOf(it) !in userHidden }.toBooleanArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.visibility_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val key = keyOf(views[which]) ?: return@setMultiChoiceItems
                if (isChecked) userHidden.remove(key) else userHidden.add(key)
                refreshVisibility()
            }
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.show_all) { _, _ -> showAll() }
            .show()
    }

    /** Aplica skin: rótulos + cores dos botões, analógicos e fundo. */
    private fun applySkin(skin: Skin) {
        currentSkin = skin
        for (id in gameplayBtnIds) {
            val b = findViewById<Button>(id)
            val sb = keyOf(b)?.let { skin.buttons[it] }
            if (sb != null) {
                b.text = sb.label
                b.setTextColor(sb.fg)
                b.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 24f
                    setColor(sb.bg)
                }
            } else {
                b.setTextColor(0xFFFFFFFF.toInt())
                b.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 24f
                    setColor(0xFF616161.toInt())
                }
            }
        }
        findViewById<JoystickView>(R.id.joyLeft).setColors(skin.joyBase, skin.joyKnob)
        findViewById<JoystickView>(R.id.joyRight).setColors(skin.joyBase, skin.joyKnob)
        val dpadSkin = skin.buttons["btnUp"]
        findViewById<DPadView>(R.id.dpad).setColors(
            dpadSkin?.bg ?: 0xFF616161.toInt(), dpadSkin?.fg ?: 0xFFFFFFFF.toInt())
        findViewById<FloatingStickArea>(R.id.floatLeft).setColors(skin.joyBase, skin.joyKnob)
        findViewById<FloatingStickArea>(R.id.floatRight).setColors(skin.joyBase, skin.joyKnob)
        // Macros têm cor própria (roxo) em qualquer skin, p/ achar fácil na tela.
        for (id in macroBtnIds) {
            findViewById<Button>(id).apply {
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 24f
                    setColor(0xFF6A1B9A.toInt())
                }
            }
        }
        root.setBackgroundColor(skin.background)
        getSharedPreferences("phonepad_ui", MODE_PRIVATE).edit()
            .putString("skin", skin.id).apply()
    }

    private fun showSkinPicker() {
        val titles = Skins.ALL.map { it.title }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.skin_title)
            .setItems(titles) { _, which ->
                applySkin(Skins.ALL[which])
                Toast.makeText(this, getString(R.string.skin_applied, Skins.ALL[which].title), Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun resizeSelected(delta: Float) {
        val v = selected ?: return
        val sc = (v.scaleX + delta).coerceIn(0.5f, 2.0f)
        v.scaleX = sc
        v.scaleY = sc
        placeClamped(v, v.translationX, v.translationY)
    }

    private fun collectProfile(): ControllerProfileStore.Profile {
        val w = root.width.takeIf { it > 0 }
            ?: return ControllerProfileStore.Profile(emptyMap(), hiddenKeys(), currentSkin.id, floatL, floatR)
        val h = root.height.takeIf { it > 0 }
            ?: return ControllerProfileStore.Profile(emptyMap(), hiddenKeys(), currentSkin.id, floatL, floatR)
        val blocks = buildMap {
            for (v in elementViews()) {
                val key = keyOf(v) ?: continue
                put(key, ControllerProfileStore.Block(v.translationX / w, v.translationY / h, v.scaleX))
            }
        }
        return ControllerProfileStore.Profile(blocks, hiddenKeys(), currentSkin.id, floatL, floatR, macros)
    }

    private fun applyProfile(p: ControllerProfileStore.Profile) {
        applySkin(Skins.byId(p.skin))
        applyStickMode(p.floatL, p.floatR)
        macros = p.macros
        val w = root.width.takeIf { it > 0 } ?: return
        val h = root.height.takeIf { it > 0 } ?: return
        val blocks = resolveBlocks(p.blocks, w.toFloat(), h.toFloat())
        for (v in elementViews()) {
            val key = keyOf(v) ?: continue
            val b = blocks[key] ?: continue
            if (!b.fx.isFinite() || !b.fy.isFinite()) continue
            v.scaleX = b.s.coerceIn(0.5f, 2.0f)
            v.scaleY = v.scaleX
            placeClamped(v, b.fx * w, b.fy * h)
        }
        userHidden.clear()
        userHidden.addAll(migrateHidden(p.hidden))
        applyMacrosToUi()
        updateTopExclude()
    }

    /**
     * Posição de cada elemento a partir do perfil. Perfil novo: usa a chave do próprio elemento.
     * Perfil antigo (blocos "blockFace", "blockDpad"...): cada elemento mantém o mesmo lugar dentro
     * do bloco, e o bloco vai p/ onde o usuário tinha deixado (a escala gira em volta do centro
     * do bloco, como antes). Elemento sem nada no perfil usa o padrão.
     */
    private fun resolveBlocks(
        saved: Map<String, ControllerProfileStore.Block>, w: Float, h: Float
    ): Map<String, ControllerProfileStore.Block> {
        val out = mutableMapOf<String, ControllerProfileStore.Block>()
        for (v in elementViews()) {
            val key = keyOf(v) ?: continue
            val direct = saved[key]
            if (direct != null) { out[key] = direct; continue }
            val def = defaults[key]
            val gKey = groupOf[key]
            val gb = if (gKey != null) saved[gKey] else null
            val gf = if (gKey != null) groupFrames[gKey] else null
            if (gb != null && gf != null && def != null) {
                val dx = gb.fx * w - gf.left
                val dy = gb.fy * h - gf.top
                val gcx = gf.centerX()
                val gcy = gf.centerY()
                val ecx = def.fx * w + v.width / 2f
                val ecy = def.fy * h + v.height / 2f
                val ncx = gcx + dx + gb.s * (ecx - gcx)
                val ncy = gcy + dy + gb.s * (ecy - gcy)
                out[key] = ControllerProfileStore.Block(
                    (ncx - v.width / 2f) / w, (ncy - v.height / 2f) / h, gb.s)
            } else if (def != null) {
                out[key] = def
            }
        }
        return out
    }

    /** Perfis antigos ocultavam as 4 setas do D-pad separadas; agora é um elemento só. */
    private fun migrateHidden(hidden: Set<String>): Set<String> {
        val arrows = listOf("btnUp", "btnDown", "btnLeft", "btnRight")
        val out = hidden.toMutableSet()
        if (arrows.all { it in out }) out.add("dpad")
        out.removeAll(arrows.toSet())
        return out
    }

    // ---------- modo fixo vs área flutuante ----------

    /**
     * Recalcula a faixa do topo que não vira joystick (gatilhos + botões de sistema).
     * Só conta o que ainda está no topo da tela: se o usuário levou o LT p/ baixo,
     * ele não pode empurrar a faixa e comer a área do analógico.
     */
    private fun updateTopExclude() {
        val h = root.height.takeIf { it > 0 } ?: return
        val ids = listOf(
            R.id.btnLT, R.id.btnLB, R.id.btnRB, R.id.btnRT,
            R.id.btnBack, R.id.btnStart, R.id.btnDisconnect
        )
        val bottoms = ids.mapNotNull { id ->
            val v = findViewById<View>(id)
            if (v == null || v.visibility != View.VISIBLE) return@mapNotNull null
            val top = v.translationY + v.height * (1f - v.scaleY) / 2f
            val bottom = v.translationY + v.height * (1f + v.scaleY) / 2f
            if (top < h * 0.35f) bottom else null
        }
        val exclude = if (bottoms.isEmpty()) 0f
        else bottoms.maxOrNull()!! + 8f * resources.displayMetrics.density
        findViewById<FloatingStickArea>(R.id.floatLeft).topExcludePx = exclude
        findViewById<FloatingStickArea>(R.id.floatRight).topExcludePx = exclude
    }

    /** Troca fixo <-> área flutuante por lado. O fixo some, a área assume; botões continuam por cima. */
    private fun applyStickMode(leftFloat: Boolean, rightFloat: Boolean) {
        floatL = leftFloat
        floatR = rightFloat
        findViewById<FloatingStickArea>(R.id.floatLeft).visibility = if (leftFloat) View.VISIBLE else View.GONE
        findViewById<FloatingStickArea>(R.id.floatRight).visibility = if (rightFloat) View.VISIBLE else View.GONE
        // O fixo some SEMPRE que o lado está em modo área (jogo e edição) —
        // só respeita o 👁 do usuário quando o lado está em modo fixo.
        refreshVisibility()
        findViewById<FloatingStickArea>(R.id.floatLeft).invalidate()
        findViewById<FloatingStickArea>(R.id.floatRight).invalidate()
        getSharedPreferences("phonepad_ui", MODE_PRIVATE).edit()
            .putBoolean("floatL", leftFloat)
            .putBoolean("floatR", rightFloat)
            .apply()
    }

    /** Diálogo do botão 🕹: cada analógico escolhe entre fixo e área flutuante. Salvo no perfil. */
    private fun showStickModeDialog() {
        val leftBox = CheckBox(this).apply {
            text = getString(R.string.stick_left_float)
            isChecked = floatL
        }
        val rightBox = CheckBox(this).apply {
            text = getString(R.string.stick_right_float)
            isChecked = floatR
        }
        val hint = TextView(this).apply {
            text = getString(R.string.stick_mode_hint)
            textSize = 12f
            setPadding(0, 8, 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(leftBox)
            addView(rightBox)
            addView(hint)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.stick_mode_title)
            .setView(layout)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                applyStickMode(leftBox.isChecked, rightBox.isChecked)
                Toast.makeText(this, R.string.stick_mode_saved_hint, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- macros (combos segurados) ----------

    /** Rótulo do botão na skin atual (A/B/X/Y, ✕/○/□/△, L1/R1/L2/R2…). */
    private fun skinLabel(key: String, fallback: String): String =
        currentSkin.buttons[key]?.label ?: fallback

    @SuppressLint("ClickableViewAccessibility")
    private fun wireMacroButton(id: Int, key: String) {
        val b = findViewById<Button>(id)
        bindTouch(b) { e ->
            val m = macros[key] ?: MacroDef()
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (m.isEmpty()) {
                        Toast.makeText(this, R.string.macro_empty_hint, Toast.LENGTH_SHORT).show()
                        true
                    } else {
                        macroDown(key, m); b.isPressed = true; buzz(); true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!m.isEmpty()) macroUp(key, m)
                    b.isPressed = false
                    true
                }
                else -> false
            }
        }
    }

    private fun macroDown(key: String, m: MacroDef) {
        pressBits(m.bits)
        if (m.lt) pressLt()
        if (m.rt) pressRt()
        if (m.hasStickL()) { stickLDrivers[key] = m.lx to m.ly; syncStickL() }
        if (m.hasStickR()) { stickRDrivers[key] = m.rx to m.ry; syncStickR() }
    }

    private fun macroUp(key: String, m: MacroDef) {
        releaseBits(m.bits)
        if (m.lt) releaseLt()
        if (m.rt) releaseRt()
        if (stickLDrivers.remove(key) != null) syncStickL()
        if (stickRDrivers.remove(key) != null) syncStickR()
    }

    /** Atualiza o texto de cada botão de macro; os vazios somem do jogo (aparecem na edição). */
    private fun applyMacrosToUi() {
        for (i in macroKeys.indices) {
            val m = macros[macroKeys[i]] ?: MacroDef()
            findViewById<Button>(macroBtnIds[i]).text =
                if (m.name.isBlank()) "M${i + 1}" else m.name
        }
        if (layoutReady) refreshVisibility()
    }

    /** Lista M1..M4 com o resumo do combo (nomes da skin atual). Toque edita. */
    private fun showMacroList() {
        val labels = macroKeys.mapIndexed { i, k ->
            val m = macros[k] ?: MacroDef()
            val t = if (m.name.isBlank()) "M${i + 1}" else m.name
            val s = MacroDef.summary(m, ::skinLabel)
            if (s.isEmpty()) "$t — ${getString(R.string.macro_empty)}" else "$t: $s"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.macros_title)
            .setItems(labels) { _, which -> showMacroEditor(macroKeys[which]) }
            .show()
    }

    /** Editor do combo: nome + botões segurados juntos + direção de cada analógico. */
    private fun showMacroEditor(key: String) {
        val idx = macroKeys.indexOf(key)
        val cur = macros[key] ?: MacroDef()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val nameInput = EditText(this).apply {
            hint = getString(R.string.macro_name_hint)
            setText(cur.name)
        }
        col.addView(nameInput)

        fun sectionTitle(res: Int) {
            col.addView(TextView(this).apply {
                text = getString(res)
                textSize = 13f
                setPadding(0, 20, 0, 4)
            })
        }
        sectionTitle(R.string.macro_buttons_section)
        // (chave skin, rótulo padrão, bit do protocolo)
        val rows = listOf(
            Triple("btnA", "A", 0), Triple("btnB", "B", 1),
            Triple("btnX", "X", 2), Triple("btnY", "Y", 3),
            Triple("btnLB", "LB", 4), Triple("btnRB", "RB", 5),
            Triple("btnL3", "L3", 8), Triple("btnR3", "R3", 9),
            Triple("btnBack", "Back", 6), Triple("btnStart", "Start", 7),
            Triple("btnUp", "▲", 10), Triple("btnDown", "▼", 11),
            Triple("btnLeft", "◀", 12), Triple("btnRight", "▶", 13)
        )
        val grid = GridLayout(this).apply { columnCount = 2 }
        val boxes = rows.map { (k, fb, bit) ->
            bit to CheckBox(this).apply {
                text = skinLabel(k, fb)
                textSize = 14f
                isChecked = cur.bits and (1 shl bit) != 0
            }.also { grid.addView(it) }
        }
        col.addView(grid)
        val ltBox = CheckBox(this).apply {
            text = skinLabel("btnLT", "LT"); textSize = 14f; isChecked = cur.lt
        }
        val rtBox = CheckBox(this).apply {
            text = skinLabel("btnRT", "RT"); textSize = 14f; isChecked = cur.rt
        }
        col.addView(ltBox)
        col.addView(rtBox)

        fun stickSpinner(labelRes: Int, x: Float, y: Float): Spinner {
            col.addView(TextView(this).apply {
                text = getString(labelRes); textSize = 13f; setPadding(0, 20, 0, 4)
            })
            return Spinner(this).apply {
                adapter = ArrayAdapter(
                    this@ControllerActivity,
                    android.R.layout.simple_spinner_item,
                    MacroDef.DIRS.map { it.first }
                ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
                setSelection(MacroDef.dirIndexOf(x, y))
            }.also { col.addView(it) }
        }
        val spL = stickSpinner(R.string.el_left_stick, cur.lx, cur.ly)
        val spR = stickSpinner(R.string.el_right_stick, cur.rx, cur.ry)

        val scroll = ScrollView(this).apply { addView(col) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.macro_edit_title, if (cur.name.isBlank()) "M${idx + 1}" else cur.name))
            .setView(scroll)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                var bits = 0
                for ((bit, box) in boxes) if (box.isChecked) bits = bits or (1 shl bit)
                val (lx, ly) = MacroDef.DIRS[spL.selectedItemPosition].second
                val (rx, ry) = MacroDef.DIRS[spR.selectedItemPosition].second
                macros = macros + (key to MacroDef(
                    name = nameInput.text.toString().trim(),
                    bits = bits, lt = ltBox.isChecked, rt = rtBox.isChecked,
                    lx = lx, ly = ly, rx = rx, ry = ry
                ))
                applyMacrosToUi()
                Toast.makeText(this, R.string.macro_saved_hint, Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton(R.string.macro_clear) { _, _ ->
                macros = macros + (key to MacroDef())
                applyMacrosToUi()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- perfis ----------

    private fun refreshProfiles() {
        val names = ControllerProfileStore.names(this)
        profileAdapter.clear()
        profileAdapter.add(getString(R.string.profiles_hint))
        profileAdapter.addAll(names)
        profileAdapter.notifyDataSetChanged()
        findViewById<Spinner>(R.id.spProfiles).setSelection(0)
    }

    private fun askSaveProfile() {
        val profile = collectProfile()
        if (profile.blocks.isEmpty()) return
        val input = EditText(this).apply {
            hint = getString(R.string.profile_name_hint)
            setText(ControllerProfileStore.last(this@ControllerActivity) ?: "")
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.save_profile_title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "Perfil ${System.currentTimeMillis()}" }
                ControllerProfileStore.save(this, name, profile)
                refreshProfiles()
                Toast.makeText(this, getString(R.string.profile_saved, name), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteSelectedProfile() {
        val sp = findViewById<Spinner>(R.id.spProfiles)
        if (sp.selectedItemPosition <= 0) return
        val name = profileAdapter.getItem(sp.selectedItemPosition) ?: return
        ControllerProfileStore.delete(this, name)
        refreshProfiles()
        Toast.makeText(this, getString(R.string.profile_deleted, name), Toast.LENGTH_SHORT).show()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    /** Esconde botões de sistema (voltar/home/recentes). Respeita o switch da conexão. */
    private fun applyImmersive() {
        val immersive = getSharedPreferences("phonepad_ui", MODE_PRIVATE)
            .getBoolean("immersive", true)
        if (!immersive) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
        }
    }

    override fun onDestroy() {
        if (isFinishing) Session.stop()
        super.onDestroy()
    }
}
