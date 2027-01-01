package tv.cleanyour.core.flows

import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import tv.cleanyour.core.model.BlobRef
import tv.cleanyour.core.model.PackageName
import tv.cleanyour.core.spec.DecodeResult
import tv.cleanyour.core.spec.DockLayers
import tv.cleanyour.core.spec.GlowChoice
import tv.cleanyour.core.spec.LauncherConfigCodec
import tv.cleanyour.core.spec.LauncherConfigDoc
import tv.cleanyour.core.spec.LookExtras
import tv.cleanyour.core.spec.LookGates
import tv.cleanyour.core.spec.LookKeys
import tv.cleanyour.core.spec.Looks
import tv.cleanyour.core.spec.Movement
import tv.cleanyour.core.spec.Picture
import tv.cleanyour.core.spec.PictureSource
import tv.cleanyour.core.spec.StyleId
import tv.cleanyour.core.spec.Theme
import tv.cleanyour.core.spec.ThemeSource
import tv.cleanyour.core.spec.WidgetsSettings
import tv.cleanyour.core.store.Clock

// Holds user-edited overrides from the searchable CleanYourTV settings panel in LookAdvancedPage.
// Uses plain Kotlin primitives so UI modules do not need a direct kotlinx.serialization dependency.
object CustomLauncherOverrides {
    private val values = ConcurrentHashMap<String, JsonElement>()
    private val rawValues = ConcurrentHashMap<String, String>()

    fun setBoolean(key: String, value: Boolean) {
        values[key] = JsonPrimitive(value)
        rawValues[key] = value.toString()
    }

    fun setInt(key: String, value: Int) {
        values[key] = JsonPrimitive(value)
        rawValues[key] = value.toString()
    }

    fun setString(key: String, value: String) {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            remove(key)
        } else {
            values[key] = JsonPrimitive(trimmed)
            rawValues[key] = trimmed
        }
    }

    fun remove(key: String) {
        values.remove(key)
        rawValues.remove(key)
    }

    fun clear() {
        values.clear()
        rawValues.clear()
    }

    fun getRaw(key: String): String? = rawValues[key]

    fun allRaw(): Map<String, String> = rawValues.toMap()

    fun isEmpty(): Boolean = values.isEmpty()

    internal fun snapshot(): Map<String, JsonElement> = values.toMap()
}

// What a draft depends on besides the choice: the dock as the TV shows it (the waiting apps too)
// and the TV's other apps, the photos it can show (the kept one, one just made, the earlier look's)
// with their dims, the earlier look and what was last sent (the way back), the TV (LookTv), this
// TV's cards choice, the phone's Show launcher names, and whether the TV's own settings changed.
internal data class LookContext(
    val apps: List<AppChoice> = emptyList(),
    val others: List<AppChoice> = emptyList(),
    val mine: LookPicture.Of? = null,
    val new: LookPicture.Of? = null,
    val earlier: EarlierLook.Saved? = null,
    val sent: HomeChoice? = null,
    val tv: LookTv = LookTv(),
    val cards: Boolean = Cards.MANAGE_DEFAULT,
    val keyNames: Boolean = false,
    val tvChanged: Boolean = false,
    val pushDock: List<PackageName>? = null,
    val dockChosen: Boolean = true,
    val widgets: WidgetsSettings? = null,
) {
    val dock: List<PackageName> get() = pushDock ?: apps.map { it.pkg }
}

internal class LookDrafts(
    private val themes: ThemeSource,
    private val pictures: PictureSource,
    private val encoder: ConfigEncoder,
    private val clock: Clock,
) {
    fun theme(id: String?): Theme? = id?.let { themes.bundled().firstOrNull { t -> t.id == it } }

    fun ownColumns(themeId: String?): Int = DockLayers.columnsOf(theme(themeId)?.doc)

    fun override(themeId: String?, columns: Int?): Int? = columns?.takeIf { it in OFFERED && it != ownColumns(themeId) }

    fun pictureOptions(): List<PictureOption> {
        val today = clock.today()
        return gallery().filter { Looks.offered(it, today) }
            .map { PictureOption(it.id, it.name, it.wallpaper.path.takeIf { p -> p.startsWith("/") }, it.until, it.backgroundArgb) }
    }

    fun offered(): List<ThemeOption> {
        val today = clock.today()
        return themes.bundled().filter { Looks.offered(it.id, today) }
            .map { ThemeOption(it.id, it.name, it.description, it.wallpaper?.path?.takeIf { p -> p.startsWith("/") }) }
    }

    fun gallery(): List<Picture> = runCatching { pictures.pictures() }.getOrNull().orEmpty()

    private fun galleryPicture(id: String?): Picture? = id?.let { gallery().firstOrNull { p -> p.id == it } }

    fun datedPicture(id: String?): Boolean = galleryPicture(id)?.until != null

    fun partsOf(choice: HomeChoice?, tv: LookTv, autoPick: Boolean = true): LookParts {
        val today = clock.today()
        var chosen = true
        val p = when {
            choice == null -> { chosen = false; LookParts(StyleId.CLASSIC, LookPicture.NONE_ID, DockLayers.DEFAULT_COLUMNS) }
            !choice.isNew -> {
                chosen = false
                val id = choice.lookOn(today)?.takeIf { it in LegacyLooks.table } ?: HomeScreenMachine.DEFAULT_LOOK
                val e = LegacyLooks.of(id)
                val picture = choice.picture.takeUnless { Looks.dated(id) || it == LookPicture.NEW_ID } ?: e.picture
                LookParts(e.style, picture, choice.columns?.takeIf { it in OFFERED } ?: e.columns, false, e.movement, e.lift, e.details,
                    legacyThemeId = id)
            }
            else -> {
                val movement = Movement.of(choice.movement)
                if (movement == null) chosen = false
                val picture = (choice.picture ?: LookPicture.NONE_ID).let { id ->
                    if (galleryPicture(id)?.let { !Looks.offered(it, today) } == true) choice.previousPicture ?: LookPicture.NONE_ID else id
                }
                LookParts(StyleId.of(choice.style) ?: StyleId.CLASSIC, picture, choice.columns?.takeIf { it in OFFERED } ?: DockLayers.DEFAULT_COLUMNS,
                    choice.names ?: false, movement ?: Movement.LIVELY, choice.lift ?: false, choice.details, extras = choice.extras)
            }
        }
        val styled = if (p.style in LookGates.styles(tv.versionCode)) p
            else p.copy(style = StyleId.CLASSIC, details = LookRules.withoutStyleDetails(p.details))
        val gated = if (LookGates.reads30(tv.versionCode)) styled else styled.copy(extras = LookExtras.DEFAULT)
        return if (autoPick && !chosen) LookRules.autoPick(gated, tv.ramMb) else gated
    }

    private fun partsOf(d: LookDraft) = LookParts(d.style, d.picture ?: LookPicture.NONE_ID, d.columns, d.names, d.movement, d.lift, d.details,
        d.movementPicked, d.legacyThemeId, d.extras)

    fun pictureOf(id: String, ctx: LookContext): LookPictureInfo {
        fun photo(of: LookPicture.Of?) = of?.let { LookPictureInfo(id, it.ref, ownDim = (it.dim ?: OwnPicture.DEFAULT_DIM).coerceIn(LookRules.DIM)) }
        return when (id) {
            LookPicture.NONE_ID -> null
            LookPicture.MINE_ID -> photo(ctx.mine)
            LookPicture.NEW_ID -> photo(ctx.new)
            LookPicture.EARLIER_ID -> photo(ctx.earlier?.photo)
            else -> galleryPicture(id)?.let {
                LookPictureInfo(it.id, it.wallpaper, it.backgroundArgb, 0, it.sky, it.festival, it.until, it.accentColor)
            }
        } ?: LookPictureInfo.NONE
    }

    private var base: LookDraft? = null
    private var pending: Pending? = null
    private var notes = 0L

    private class Pending(val id: Long, val restore: (LookParts) -> LookParts)

    fun open(saved: HomeChoice?, ctx: LookContext): LookDraft {
        base = null
        pending = null
        val d = fill(partsOf(saved, ctx.tv), ctx, null)
        base = d
        return d
    }

    fun refresh(draft: LookDraft, ctx: LookContext): LookDraft = fill(partsOf(draft), ctx, draft.note)

    fun edit(draft: LookDraft, edit: LookEdit, given: LookContext): LookDraft {
        val ctx = if (edit is LookEdit.SetKeyNames) given.copy(keyNames = edit.on) else given
        val p = partsOf(draft)
        val pic = pictureOf(p.picture, ctx)
        val rows = LookRules.rows(p, pic, ctx.dock.size, ctx.tv)
        var note = draft.note
        fun touched(next: LookParts) = if (next == p) p else next.copy(legacyThemeId = null)
        fun detail(enabled: Boolean, change: LookDetails.() -> LookDetails) = if (enabled) touched(p.copy(details = p.details.change())) else p
        fun noted(kind: LookNoteKind, restore: ((LookParts) -> LookParts)?, style: StyleId? = null,
            own: List<DetailWord> = emptyList(), dropped: List<DetailWord> = emptyList()) {
            val id = ++notes
            note = LookNote(id, kind, style, own, dropped, action = restore != null)
            pending = restore?.let { Pending(id, it) }
        }
        val next: LookParts = when (edit) {
            is LookEdit.SelectStyle -> chooseStyle(p, rows, edit.style, ctx) { n, keep -> noted(LookNoteKind.STYLE_CHANGED, keep, n.style, n.own, n.dropped) }
            is LookEdit.SelectPicture -> if (edit.id != p.picture && available(edit.id, ctx))
                touched(p.copy(picture = edit.id, details = LookRules.withoutPictureDetails(p.details))) else p
            is LookEdit.SelectColumns -> if (edit.count in OFFERED) touched(p.copy(columns = edit.count)) else p
            is LookEdit.SetNames -> if (rows.names.enabled) touched(p.copy(names = edit.on)) else p
            is LookEdit.SetMovement -> touched(p.copy(movement = edit.movement, movementPicked = false))
            is LookEdit.SetLift -> if (rows.lift.enabled || !edit.on) touched(p.copy(lift = edit.on)) else p
            is LookEdit.SetBigName -> detail(rows.bigName.enabled) { copy(bigName = edit.on) }
            is LookEdit.SetGlow -> detail(rows.glow.enabled) { copy(glow = edit.glow) }
            is LookEdit.SetSpotColour -> detail(rows.spotColour.enabled) { copy(spotColour = edit.on) }
            is LookEdit.SetRing -> detail(rows.ring.enabled) { copy(ring = edit.on) }
            is LookEdit.SetBand -> detail(rows.band.enabled) { copy(band = edit.band) }
            is LookEdit.SetSeeThrough -> detail(rows.seeThrough.enabled && edit.percent in LookKeys.SEE_THROUGH) { copy(seeThrough = edit.percent) }
            is LookEdit.SetButtons -> detail(rows.buttons.enabled) { copy(buttons = edit.buttons) }
            is LookEdit.SetGreenWifi -> detail(rows.greenWifi.enabled) { copy(greenWifi = edit.on) }
            is LookEdit.SetDim -> detail(rows.dim.enabled) { copy(dim = edit.percent.coerceIn(LookRules.DIM)) }
            is LookEdit.SetSky -> detail(rows.sky.enabled) { copy(sky = edit.on) }
            is LookEdit.SetSkyStrength -> detail(rows.skyStrength.enabled) { copy(skyStrength = edit.percent.coerceIn(LookRules.SKY_STRENGTH)) }
            LookEdit.TurnGlowOff -> if (p.style == StyleId.SPOTLIGHT) detail(rows.spotColour.enabled) { copy(spotColour = false) }
                else detail(rows.glow.enabled) { copy(glow = GlowChoice.NONE) }
            LookEdit.ResetDetails -> if (rows.resettable == 0 && CustomLauncherOverrides.isEmpty()) p else {
                val before = p
                CustomLauncherOverrides.clear()
                noted(LookNoteKind.RESET, { before })
                touched(p.copy(details = LookDetails(), movement = LookGates.defaultMovement(ctx.tv.ramMb), lift = false, movementPicked = false,
                    extras = LookExtras.DEFAULT))
            }
            LookEdit.UndoChanges -> base?.takeIf { draft.changed }?.let { b ->
                val before = p
                noted(LookNoteKind.UNDONE, { before })
                partsOf(b)
            } ?: p
            LookEdit.PutBackEarlier -> ctx.earlier?.let { e ->
                noted(LookNoteKind.EARLIER_CHOSEN, null)
                earlierParts(e, ctx)
            } ?: p
            is LookEdit.NoteAction -> pending?.takeIf { it.id == edit.id }?.let { a ->
                pending = null
                note = null
                touched(a.restore(p))
            } ?: p
            is LookEdit.NoteSeen -> {
                if (note?.id == edit.id) note = null
                if (pending?.id == edit.id) pending = null
                p
            }
            is LookEdit.SetKeyNames -> p
            is LookEdit.SetExtras -> if (LookGates.reads30(ctx.tv.versionCode)) touched(p.copy(extras = edit.extras)) else p
            is LookEdit.SetBandBack -> if (rows.band.enabled) touched(p.copy(details = p.details.copy(band = edit.band), extras = p.extras.copy(noBand = false))) else p
        }
        if (next == p && note == draft.note && ctx.keyNames == draft.keyNames) return draft
        return fill(next, ctx, note)
    }

    fun selectLegacy(draft: LookDraft, themeId: String, ctx: LookContext): LookDraft =
        if (themeId == draft.legacyThemeId) draft else fill(partsOf(HomeChoice(emptyList(), themeId), ctx.tv).copy(names = draft.names), ctx, null)

    fun legacyPicture(draft: LookDraft, id: String?): String = id ?: LegacyLooks.of(draft.legacyThemeId).picture

    // Starts with the complete valid baseDoc, overlays supported theme keys (without overriding
    // columns/rows_below_dock or explicit user overrides), then applies any CustomLauncherOverrides.
    private fun buildDoc(
        p: LookParts,
        pic: LookPictureInfo,
        dock: List<PackageName>,
        cards: Boolean,
        tv: LookTv,
        fillDock: Boolean,
    ): Pair<LauncherConfigDoc, BlobRef?> {
        val (baseDoc, baseWall) = Look.docOf(p, pic, dock, cards, tv, fillDock = fillDock)
        val upstream = theme(pic.id)
        val merged = mergeDocs(baseDoc, upstream?.doc, p) ?: baseDoc
        return merged to (baseWall ?: upstream?.wallpaper)
    }

    private fun mergeDocs(
        baseDoc: LauncherConfigDoc,
        themeDoc: LauncherConfigDoc?,
        p: LookParts,
    ): LauncherConfigDoc? = runCatching {
        val baseJson = Json.parseToJsonElement(encoder.encode(baseDoc).decodeToString()).jsonObject
        val themeJson = themeDoc?.let {
            Json.parseToJsonElement(encoder.encode(it).decodeToString()).jsonObject
        }
        val d = p.details
        val safeExtraKeys = setOf("festival", "festival_until", "accent_color", "background_color")
        val protectedKeys = buildSet {
            add("dock_apps")
            add("module_cards")
            add("fill_dock")
            add("columns")
            add("rows_below_dock")
            add("wallpaper")
            add("wallpaper_rotation_minutes")
            add("wallpaper_folder")
            add("wallpapers")
            add("wallpaper_order")
            add("wallpaper_captions")
            add("wallpaper_true_color")
            if (d.bigName != null) add("dock_title")
            if (d.glow != null || d.spotColour != null) {
                add("glow")
                add("app_color_tint")
                add("halo")
            }
            if (d.ring != null) add("focus_ring")
            if (d.band != null || d.seeThrough != null) {
                add("dock_style")
                add("dock_opacity")
                add("dock_alpha")
            }
            if (d.buttons != null) add("top_bar")
            if (d.greenWifi != null) add("wifi_color")
            if (d.dim != null) add("wallpaper_dim")
            if (d.sky != null || d.skyStrength != null) add("sky_intensity")
            if (p.names) add("show_labels")
        }

        val withTheme = buildJsonObject {
            for ((k, v) in baseJson) put(k, v)
            if (themeJson != null) {
                for ((k, v) in themeJson) {
                    if ((k in baseJson || k in safeExtraKeys) && k !in protectedKeys) {
                        put(k, v)
                    }
                }
            }
        }

        val custom = CustomLauncherOverrides.snapshot()
        if (custom.isNotEmpty()) {
            val withCustom = buildJsonObject {
                for ((k, v) in withTheme) put(k, v)
                for ((k, v) in custom) {
                    if (k != "dock_apps" && k != "module_cards") {
                        put(k, v)
                    }
                }
            }
            val customDecoded = LauncherConfigCodec.decode(withCustom.toString().toByteArray(Charsets.UTF_8))
            if (customDecoded is DecodeResult.Ok) return@runCatching customDecoded.doc
        }

        when (val r = LauncherConfigCodec.decode(withTheme.toString().toByteArray(Charsets.UTF_8))) {
            is DecodeResult.Ok -> r.doc
            is DecodeResult.Rejected -> null
        }
    }.getOrNull()

    fun docOf(draft: LookDraft, dock: List<PackageName>, cards: Boolean, ctx: LookContext): Pair<LauncherConfigDoc, BlobRef?> {
        val p = partsOf(draft)
        val pic = pictureOf(p.picture, ctx)
        return buildDoc(p.copy(picture = pic.id), pic, dock, cards, ctx.tv, fillDock = !ctx.dockChosen)
    }

    private class StyleNote(val style: StyleId, val own: List<DetailWord>, val dropped: List<DetailWord>)

    private fun chooseStyle(p: LookParts, rows: LookRows, style: StyleId, ctx: LookContext,
        note: (StyleNote, ((LookParts) -> LookParts)?) -> Unit): LookParts {
        if (style == p.style || style !in LookGates.styles(ctx.tv.versionCode)) return p
        val own = LookKeys.own(p.style)
        val d = p.details
        val lost = buildList {
            if (rows.bigName.enabled && d.bigName != null && d.bigName != own.bigName) add(BIG_NAME)
            if (rows.glow.enabled && d.glow != null && d.glow != own.glow) add(GLOW)
            if (rows.spotColour.enabled && d.spotColour != null && d.spotColour != own.spotColour) add(SPOT_COLOUR)
            if (rows.ring.enabled && d.ring != null && d.ring != own.ring) add(RING)
            if (rows.band.enabled && d.band != null && d.band != own.band) add(BAND)
            if (rows.buttons.enabled && d.buttons != null && d.buttons != own.buttons) add(BUTTONS)
            if (rows.greenWifi.enabled && d.greenWifi != null && d.greenWifi != own.greenWifi) add(GREEN_WIFI)
            if (rows.seeThrough.enabled && d.seeThrough != null && d.seeThrough != LookKeys.SEE_THROUGH_DEFAULT) add(SEE_THROUGH)
        }
        val next = p.copy(style = style, details = LookRules.withoutStyleDetails(d), legacyThemeId = null)
        if (lost.isEmpty()) return next
        val probe = next.copy(details = restore(next.details, d, lost))
        val r1 = LookRules.rows(probe, pictureOf(probe.picture, ctx), ctx.dock.size, ctx.tv)
        val enabled = mapOf(BIG_NAME to r1.bigName.enabled, GLOW to r1.glow.enabled, SPOT_COLOUR to r1.spotColour.enabled,
            RING to r1.ring.enabled, BAND to r1.band.enabled, BUTTONS to r1.buttons.enabled, GREEN_WIFI to r1.greenWifi.enabled,
            SEE_THROUGH to r1.seeThrough.enabled)
        val keep = lost.filter { enabled[it] == true }
        val ownOf = lost.filter { it !in keep && (it == GLOW || it == SPOT_COLOUR) }
        val dropped = lost.filter { it !in keep && it !in ownOf }
        fun words(fields: List<String>) = fields.map(LookRules::word).distinct()
        note(StyleNote(style, words(keep + ownOf), words(dropped)),
            if (keep.isEmpty()) null else { cur -> cur.copy(details = restore(cur.details, d, keep)) })
        return next
    }

    private fun restore(into: LookDetails, from: LookDetails, fields: List<String>): LookDetails = fields.fold(into) { acc, f ->
        when (f) {
            BIG_NAME -> acc.copy(bigName = from.bigName)
            GLOW -> acc.copy(glow = from.glow)
            SPOT_COLOUR -> acc.copy(spotColour = from.spotColour)
            RING -> acc.copy(ring = from.ring)
            BAND -> acc.copy(band = from.band)
            BUTTONS -> acc.copy(buttons = from.buttons)
            GREEN_WIFI -> acc.copy(greenWifi = from.greenWifi)
            else -> acc.copy(seeThrough = from.seeThrough)
        }
    }

    private fun earlierParts(e: EarlierLook.Saved, ctx: LookContext): LookParts {
        val p = partsOf(e.choice, ctx.tv, autoPick = false).copy(movementPicked = false)
        if (p.picture != LookPicture.MINE_ID) return p
        val photo = e.photo ?: return p.copy(picture = LookPicture.NONE_ID)
        val mine = ctx.mine
        return if (mine != null && mine.ref.sha256 == photo.ref.sha256 && mine.dim == photo.dim) p else p.copy(picture = LookPicture.EARLIER_ID)
    }

    private fun available(id: String, ctx: LookContext): Boolean = when (id) {
        LookPicture.NONE_ID -> true
        LookPicture.MINE_ID -> ctx.mine != null
        LookPicture.NEW_ID -> ctx.new != null
        LookPicture.EARLIER_ID -> ctx.earlier?.photo != null
        else -> galleryPicture(id)?.let { Looks.offered(it, clock.today()) } == true
    }

    private fun fill(given: LookParts, ctx: LookContext, note: LookNote?): LookDraft {
        val pic = pictureOf(given.picture, ctx)
        val p = given.copy(picture = pic.id)
        val tv = ctx.tv
        val styles = LookGates.styles(tv.versionCode)
        val rows = LookRules.rows(p, pic, ctx.dock.size, tv)
        val dock = ctx.dock
        val (doc, wallpaper) = buildDoc(p, pic, dock, ctx.cards, tv, fillDock = !ctx.dockChosen)
        val bytes = encoder.encode(doc)
        val cards = StyleId.entries.map { s ->
            val card = p.copy(style = s, details = LookRules.withoutStyleDetails(p.details))
            val (cd, cw) = Look.docOf(card, pic, dock, ctx.cards, tv, fillDock = !ctx.dockChosen)
            StyleCard(s, previewOf(runCatching { encoder.encode(cd) }.getOrNull(), cw, ctx), s in styles)
        }
        val b = base
        val full = bytes.decodeToString()
        val changed = b != null && (full != b.fullFile || p.picture != b.picture)
        val earlier = ctx.earlier
        val wayBack = when {
            changed -> WayBack.UNDO
            earlier != null && EarlierLook.differs(earlier, ctx.sent, ctx.mine) -> WayBack.EARLIER
            else -> WayBack.NONE
        }
        val legacy = p.legacyThemeId
        return LookDraft(
            themeId = legacy ?: HomeScreenMachine.DEFAULT_LOOK, picture = p.picture, ownPictureOnly = false,
            preview = previewOf(bytes, wallpaper, ctx), columns = p.columns,
            lookColumns = legacy?.let { LegacyLooks.of(it).columns } ?: p.columns,
            style = p.style, names = p.names, movement = p.movement, movementPicked = p.movementPicked, lift = p.lift, details = p.details,
            legacyThemeId = legacy, styleCards = cards, rows = rows, changed = changed,
            newPhoto = p.picture == LookPicture.NEW_ID || p.picture == LookPicture.EARLIER_ID,
            wayBack = wayBack, note = note, styles = styles, reads27 = LookGates.reads27(tv.versionCode), ramMb = tv.ramMb,
            keyNames = ctx.keyNames, settingsFile = encoder.encode(doc.copy(dockApps = null, moduleCards = null)).decodeToString(),
            fullFile = full, apps = ctx.apps.size, waiting = DockLayers.waiting(ctx.apps.size, p.columns),
            tvChanged = ctx.tvChanged,
            reads30 = LookGates.reads30(tv.versionCode),
            extras = if (LookGates.reads30(tv.versionCode)) p.extras else LookExtras.DEFAULT,
            actingExtras = LookRules.extras(p, rows, tv),
            offeredExtras = LookRules.extras(p.copy(extras = ALL_ON), rows, tv),
            unsent = ctx.sent == null,
        )
    }

    private fun previewOf(bytes: ByteArray?, wallpaper: BlobRef?, ctx: LookContext): LookPreview? = bytes?.let {
        runCatching {
            val now = Instant.ofEpochMilli(clock.nowMs()).atZone(ZoneId.systemDefault())
            LookPreview.of(it, wallpaper, ctx.apps, ctx.others, now.toLocalDate(), now.hour * 60 + now.minute, ctx.tv.hasInputs)
                .let { p -> ctx.widgets?.let { w -> p.withWidgets(w) } ?: p }
        }.getOrNull()
    }

    fun choiceOf(draft: LookDraft, saved: HomeChoice?, dock: List<PackageName>, cards: Boolean?, picture: String, dim: Int?,
        dockChosen: Boolean = true): HomeChoice =
        HomeChoice(dock, themeId = null, cards = cards, picture = picture, dim = dim, columns = draft.columns,
            style = draft.style.id, movement = draft.movement.id, lift = draft.lift, names = draft.names, details = draft.details,
            previousPicture = previousPicture(saved, picture), extras = draft.extras, dockChosen = dockChosen)

    private fun previousPicture(saved: HomeChoice?, next: String): String? {
        if (!datedPicture(next)) return null
        val current = saved?.let { if (it.isNew) it.picture else partsOf(it, LookTv(), autoPick = false).picture }
        val earlier = saved?.previousPicture
        return when {
            current == next -> earlier
            datedPicture(current) -> earlier
            else -> current
        }
    }

    fun docOf(choice: HomeChoice, dock: List<PackageName>, cards: Boolean, mine: BlobRef?, tv: LookTv): Pair<LauncherConfigDoc, BlobRef?> {
        if (!choice.isNew) {
            val theme = theme(choice.lookOn(clock.today()))
            val picture = if (choice.picture == LookPicture.MINE_ID) mine?.let { OwnPicture.mine(it, choice.dim) } else LookPicture.of(choice.picture, pictures)
            return Look.docOf(theme, dock, cards, picture, override(theme?.id, choice.columns), fillDock = !choice.dockChosen)
        }
        val ctx = LookContext(mine = mine?.let { OwnPicture.mine(it, choice.dim) }, tv = tv)
        val p = partsOf(choice, tv)
        val pic = pictureOf(p.picture, ctx)
        return buildDoc(p.copy(picture = pic.id), pic, dock, cards, tv, fillDock = !choice.dockChosen)
    }

    fun previewOf(choice: HomeChoice, dock: List<AppChoice>, others: List<AppChoice>, cards: Boolean, mine: BlobRef?, tv: LookTv,
        widgets: WidgetsSettings? = null): LookPreview? =
        runCatching { docOf(choice, dock.map { it.pkg }, cards, mine, tv) }.getOrNull()?.let { (doc, wallpaper) ->
            previewOf(runCatching { encoder.encode(doc) }.getOrNull(), wallpaper, LookContext(dock, others, tv = tv, widgets = widgets))
        }

    fun styleOf(choice: HomeChoice?, tv: LookTv): StyleId? = choice?.let { partsOf(it, tv, autoPick = false).style }
    fun pictureIdOf(choice: HomeChoice?, tv: LookTv): String? = choice?.let { partsOf(it, tv, autoPick = false).picture }

    companion object {
        val OFFERED = DockLayers.MIN_OFFERED_COLUMNS..DockLayers.MAX_OFFERED_COLUMNS

        private val ALL_ON = LookExtras(oneRow = true, bandAll = true, noBand = true, hideGreeting = true, dateBelow = true, brightDate = true,
            wifiWarnings = true, tiles = tv.cleanyour.core.spec.TilesChoice.ICONS, highlight = tv.cleanyour.core.spec.HighlightChoice.RIM)

        private const val BIG_NAME = "bigName"
        private const val GLOW = "glow"
        private const val SPOT_COLOUR = "spotColour"
        private const val RING = "ring"
        private const val BAND = "band"
        private const val BUTTONS = "buttons"
        private const val GREEN_WIFI = "greenWifi"
        private const val SEE_THROUGH = "seeThrough"
    }
}
