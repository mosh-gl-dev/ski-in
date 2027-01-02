package app.skiin.community

import app.skiin.partner.PartnerJoinLink
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.avatar.MyAvatar
import app.skiin.core.packs.QueueItem
import app.skiin.core.planner.AddDraft
import app.skiin.core.planner.AddError
import app.skiin.core.planner.AddField
import app.skiin.core.planner.AddPoint
import app.skiin.core.planner.AddRules
import app.skiin.core.planner.CommunityItem
import app.skiin.core.planner.ItemKind
import app.skiin.core.planner.MapSpot
import app.skiin.core.planner.MapSpots
import app.skiin.core.planner.PlannerRules
import app.skiin.group.GroupRepo
import app.skiin.group.NameFirst
import app.skiin.group.NameFor
import app.skiin.group.NoNameStep
import app.skiin.net.Api
import app.skiin.packs.PackAskDialogs
import app.skiin.packs.PackDownloads
import app.skiin.packs.PackLocal
import app.skiin.packs.PackStore
import app.skiin.packs.rememberPackAsk
import app.skiin.sitepage.SitePageRules
import app.skiin.sites.SiteText
import app.skiin.sites.Sites
import app.skiin.ui.AskDialog
import app.skiin.ui.ChoiceChip
import app.skiin.ui.Dest
import app.skiin.ui.DialogText
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.ShellState
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The draft of each site's form, kept while the app runs ("טיוטת הטופס נשמרת עד שליחה או יציאה מאושרת"): the form
 * can be left for a moment (the map, a call) and comes back as it was.
 */
private object AddDrafts {
    val bySite = HashMap<String, AddDraft>()

    /**
     * The send the server refused for the missing display name, as it was (with its "update this one" choice),
     * while "הדמות שלי" covers the form: sent again once the name is saved (spec 10, rule 2).
     */
    val heldBySite = HashMap<String, AddDraft>()
}

/**
 * "מחק הכול" (the account's wipe): the forms the erased person left half written are dropped from memory. On the main
 * thread, like every other use of the drafts.
 */
fun forgetAddDrafts() {
    AddDrafts.bySite.clear()
    AddDrafts.heldBySite.clear()
    PhotoDrafts.forgetAll()
}

/** How long after the last change of the form its text is written down (PhotoDrafts.saveText). */
private const val DRAFT_SAVE_MS = 500L

/**
 * The send of a form, apart from the screen that started it. The screen is thrown away when the phone is turned or
 * another screen covers it, while the upload goes on; were the send the screen's own, its end would reach nobody:
 * the form would come back full and a second "שלח" would send everything again. So it runs in the app's scope
 * (PhotoDrafts.scope), one at a time for each site: [PhotoDrafts.sending] shows the form as busy also when it was
 * made anew, the draft is emptied here the moment the server took it or the queue has it, and how it ended waits in
 * [PhotoDrafts.outcome] for the form to go on from (close, ask the name, show why it failed).
 */
private object AddSends {
    fun start(ctx: Context, d: AddDraft, pushed: Boolean) {
        val site = d.site
        if (PhotoDrafts.sending[site] == true) return
        val appCtx = ctx.applicationContext
        // the photos as they are now: a send that waited for a name goes with the photos the form still holds
        val pictures = PhotoDrafts.photos(site).map { PhotoToSend(it.cid, it.data) }
        val batch = PhotoDrafts.batch(site)
        PhotoDrafts.sending[site] = true
        PhotoDrafts.outcome.remove(site)
        PhotoDrafts.scope.launch {
            val r: SendResult = try {
                withContext(Dispatchers.IO) {
                    if (d.kind == ItemKind.PHOTO) ItemQueue.sendPhotos(appCtx, d, pictures, batch) else ItemQueue.send(appCtx, d)
                }
            } catch (e: Exception) {
                SendResult.Failed("server", "")                // the queue could not be written, and the like
            }
            val done = r is SendResult.Sent || r is SendResult.Queued
            if (done) {
                AddDrafts.bySite.remove(site)
                PhotoDrafts.clear(appCtx, site)
                Toast.makeText(appCtx, if (r is SendResult.Sent) R.string.add_sent else R.string.add_queued, Toast.LENGTH_LONG).show()
            }
            PhotoDrafts.outcome[site] = SendOutcome(r, d, pushed)
            PhotoDrafts.sending.remove(site)
        }
    }
}

/** "הוספת מידע" (spec 07) for [site], with [kind] marked ("מסעדה" when none was given). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddInfoRoute(state: ShellState, site: String, kind: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    remember { MyAvatar.load(context) }
    // False only the first time the form is composed: coming back from "הדמות שלי" the draft returns as it was left
    // ("חוזר לטופס המלא", spec 07), and the kind the form was opened with does not undo a kind chosen since.
    var opened by rememberSaveable { mutableStateOf(false) }
    // How a send ended before this form was opened anew (its form was left while it was on its way): not this
    // form's to act on. A form that comes back (the phone turned, a screen over it closed) does act on it.
    val staleOutcome = remember { if (!opened && PhotoDrafts.sending[site] != true) PhotoDrafts.outcome[site] else null }
    var draft by remember {
        // in memory while the app runs; from its file when Android ended the app in between (the camera was open)
        val start = AddDrafts.bySite[site] ?: PhotoDrafts.loadText(context, site) ?: AddDraft(site)
        val first = if (opened) start else ItemKind.of(kind)?.let { start.copy(kind = it) } ?: start
        // kept from the first moment: the map's "בחירת נקודה" takes the form off the screen, and the form that comes
        // back must find the kind it was opened with even when nothing was typed before the point was asked for
        AddDrafts.bySite[site] = first
        mutableStateOf(first)
    }
    LaunchedEffect(Unit) { opened = true }
    // The send that was cut to give a name (a NameFor key), kept while "הדמות שלי" covers the form.
    var nameFor by rememberSaveable { mutableStateOf<String?>(null) }
    fun set(d: AddDraft) {
        draft = d
        AddDrafts.bySite[site] = d
    }
    // the photos of the kind "תמונה": kept with the draft apart from this screen (PhotoDrafts), so the map's "בחירת
    // נקודה", "הדמות שלי" and a turn of the phone do not lose them, nor the ones still being made small
    val photos = PhotoDrafts.bySite[site] ?: emptyList()
    val preparing = (PhotoDrafts.preparing[site] ?: 0) > 0
    LaunchedEffect(Unit) { PhotoDrafts.restore(context, site) }
    // the text is written down a moment after it last changed, while this is still the draft of the form
    LaunchedEffect(draft) {
        delay(DRAFT_SAVE_MS)
        if (AddDrafts.bySite[site] === draft) PhotoDrafts.saveText(context, draft)
    }
    val catalogSite by produceState(Sites.cached()?.site(site), site) {
        if (value == null) value = withContext(Dispatchers.IO) { Sites.catalog(context)?.site(site) }
    }
    val community by produceState(CommunityState.LOADING, site) { value = withContext(Dispatchers.IO) { CommunityRepo.load(context, site) } }
    // read again when a pack is written: the map that was asked for from this form arrives while the form is open
    val packTick by PackStore.changes.collectAsStateWithLifecycle()
    val mapHere = remember(site, packTick) { PackStore.onDevice(context, site) }
    // Spec 07: "מפת המדינה לא הורדה: לחיצה על 'איפה על ההר' מציגה שאלת הורדה עם הגודל ב-MB". The one download question
    // of the app; the download then runs apart from this screen and the form stays as it is, with its draft.
    // [wantPoint]: the point was asked for without the map, so "בחירת נקודה" opens when the map is here.
    var wantPoint by rememberSaveable { mutableStateOf(false) }
    val packAsk = rememberPackAsk(onStarted = { wantPoint = true })
    val packsNow by PackDownloads.now.collectAsStateWithLifecycle()
    val indexTick by PackLocal.indexTick.collectAsStateWithLifecycle()
    // the country whose pack holds the site, once an index is kept: its download may be on its way already
    val packCountry by produceState<String?>(null, site, indexTick, mapHere) {
        value = if (mapHere) null else withContext(Dispatchers.IO) { PackLocal.index(context)?.countryOf(site) }
    }
    val packTarget = packCountry?.let { QueueItem.ofCountry(it) }
    val packPercent = packTarget?.let { packsNow.progress[it]?.percent } ?: 0
    val whereLoad = packTarget?.let { WhereRules.load(packsNow.state(it), it in packsNow.running, packPercent) }
    val spots by produceState(emptyList<MapSpot>(), site, mapHere) { if (mapHere) value = withContext(Dispatchers.IO) { spotsOf(context, site) } }
    val group by GroupRepo.state.collectAsStateWithLifecycle()
    // the map's "בחירת נקודה" mode, when it exists, hands its point back here
    LaunchedEffect(Unit) {
        val p = PointPick.take(site) ?: return@LaunchedEffect
        set(draft.copy(point = AddPoint(p.first, p.second, p.third ?: "")))
    }
    var touched by remember { mutableStateOf(emptySet<AddField>()) }
    // a send on its way (also one started by the form this one replaced), or a question to the server before it
    val sending = PhotoDrafts.sending[site] == true
    var checking by remember { mutableStateOf(false) }
    val busy = sending || checking
    // the map that was asked for is on the phone: the form goes on to the point, as the tap meant
    LaunchedEffect(wantPoint, mapHere, busy) {
        if (WhereRules.goOn(wantPoint, mapHere, busy)) {
            wantPoint = false
            state.go(Dest.MapPick(site))
        }
    }
    /** A tap on "איפה על ההר": the point, or first the map (WhereRules.tap). */
    fun pickPoint() {
        when (WhereRules.tap(mapHere, whereLoad)) {
            WhereTap.PICK -> state.go(Dest.MapPick(site))
            WhereTap.ASK -> packAsk.site(site)
            WhereTap.WAIT -> wantPoint = true
            // paused, failed or waiting for Wi-Fi: "מפות ואחסון" has the buttons for it; the draft stays kept
            WhereTap.PACKS -> {
                wantPoint = true
                state.go(Dest.Packs)
            }
        }
    }
    var message by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var dup by remember { mutableStateOf<CommunityItem?>(null) }
    /** The display name this phone knows: the group's state has it from the server, "הדמות שלי" from a save here. */
    fun myName(): String = GroupRepo.state.value.myName.ifEmpty { MyAvatar.name }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { ItemQueue.flush(context) }
        // "פריט שלא נשלח במשך 30 ימים נמחק מהתור, והמשתמש מקבל הודעה"
        if (ItemQueue.dropped > 0) {
            message = context.getString(R.string.add_queue_dropped)
            ItemQueue.seenDropped()
        }
        // an item of the queue the server would not take is gone: said once, not left to be wondered about
        if (ItemQueue.refused > 0) {
            message = context.getString(R.string.add_queue_refused)
            ItemQueue.seenRefused()
        }
        // An item queued without signal waits only for a display name. When this phone has one (saved in "הדמות
        // שלי" and not at the server yet) it is handed over and the queue sent; without one nothing is asked on
        // opening the form: "שלח" asks (below), and a send that goes through takes the queue with it.
        val known = myName()
        if (ItemQueue.waitsName && !NameFirst.needed(known)) {
            runCatching { GroupRepo.setName(context, known) }
            withContext(Dispatchers.IO) { ItemQueue.flush(context) }
        }
    }

    fun close() {
        AddDrafts.bySite.remove(site)
        PhotoDrafts.clear(context, site)
        state.back()
    }
    /** "יציאה עם קלט שלא נשלח": a chosen photo is input too. */
    fun dirty(): Boolean = draft.dirty || PhotoDrafts.photos(site).isNotEmpty()
    /** Back: while a send is on its way the form is only left (the send empties it when it ends), never asked about. */
    fun leave() {
        when {
            PhotoDrafts.sending[site] == true -> state.back()
            dirty() -> leaving = true
            else -> close()
        }
    }
    BackHandler { leave() }
    val pickers = rememberPhotoPickers(
        site,
        // Android may end the app while the picker or the camera covers it: the text is written down first
        onLeave = { PhotoDrafts.saveText(context, draft) },
        onNoApp = { message = context.getString(R.string.w8_photo_no_app) },
    )
    // what became of the photos that were picked (PhotoDrafts made them small apart from this screen): said once
    val notice = PhotoDrafts.notice[site]
    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        PhotoDrafts.notice.remove(site)
        message = when {
            n.full -> context.getString(R.string.w8_photo_full, PhotoRules.MAX_PHOTOS)
            n.unread > 0 && n.read == 0 -> context.getString(R.string.w8_photo_unreadable)
            n.unread > 0 -> context.getString(R.string.w8_photo_some_unreadable)
            else -> null
        }
    }

    val texts = errorTexts()
    // checked as the server will count it (runs of spaces as one): what passes here is not refused later for its length
    val errors = AddRules.errors(ItemRules.normal(draft))
    fun err(f: AddField): String? = if (f in touched) errors[f]?.let { texts[it] } else null

    /** Spec 10, rule 2: to the field "השם שלי" of "הדמות שלי"; back here [what] goes on (the effect further down). */
    fun askName(what: NameFor) {
        nameFor = what.key
        state.go(Dest.Avatar(nameFirst = true, nameNeeded = true))
    }

    /**
     * [pushed]: this send already handed the phone's name to the server, so a second refusal for it is a failure.
     * The send runs apart from this screen (AddSends); how it ended comes back through PhotoDrafts.outcome, below.
     */
    fun send(d: AddDraft, pushed: Boolean = false) {
        message = null
        AddSends.start(context, d, pushed)
    }

    /** The duplicate question first (spec 07, "כפילות"): the copy of the page, then the server when it answers. */
    fun trySend() {
        // "משתמש בלי שם תצוגה שלוחץ שלח מועבר לשדה השם שלי" (spec 07): before anything is sent or queued
        if (NameFirst.needed(myName())) return askName(NameFor.Send)
        val approved = community.page?.items.orEmpty().filter { !it.pending }
        AddRules.duplicate(draft, approved)?.let { dup = it; return }
        val p = draft.point
        if (p == null || (draft.kind != ItemKind.FOOD && draft.kind != ItemKind.RENT)) return send(draft)
        checking = true
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    val body = JSONObject().put("kind", draft.kind.key).put("name", ItemRules.clean(draft.name)).put("lat", p.lat).put("lon", p.lon)
                    Api.call(context, "POST", "/v1/sites/$site/items/check", body).optJSONObject("dup")
                }.getOrNull()
            }
            checking = false
            if (found != null) {
                dup = CommunityItem(found.optString("id"), draft.kind, found.optString("name"), "", null, null, null, null, "", false)
            } else send(draft)
        }
    }

    // How the send ended (AddSends): the form goes on from it, also a form made anew while the send was on its way.
    val outcome = PhotoDrafts.outcome[site]
    LaunchedEffect(outcome) {
        val o = outcome ?: return@LaunchedEffect
        PhotoDrafts.outcome.remove(site)
        if (o === staleOutcome) return@LaunchedEffect
        val d = o.draft
        when (val r = o.result) {
            // "קיבלנו. המידע בבדיקה" / "נשמר. יישלח כשתחזור קליטה" was said and the draft emptied where the send ended
            SendResult.Sent, SendResult.Queued -> close()
            SendResult.NeedName -> {
                val known = myName()
                when (NameFirst.onNoName(known, o.pushed)) {
                    NoNameStep.ASK -> {
                        AddDrafts.heldBySite[site] = d
                        askName(NameFor.Resend)
                    }
                    // saved on this phone and still on its way to the server: handed over now, sent once more
                    NoNameStep.PUSH -> {
                        checking = true
                        runCatching { GroupRepo.setName(context, known) }
                        checking = false
                        send(d, pushed = true)
                    }
                    NoNameStep.FAIL -> message = context.getString(R.string.add_failed)
                }
            }
            is SendResult.Failed -> message = r.he.ifEmpty {
                context.getString(
                    when (r.code) {
                        "items_full" -> R.string.add_full
                        "proposals_full" -> R.string.add_proposals_full
                        "outside_site" -> R.string.add_outside
                        PhotoRules.QUEUE_FULL -> R.string.w8_photo_queue_full
                        else -> R.string.add_failed
                    },
                )
            }
        }
    }

    // Back from "הדמות שלי" with a name: the send that was cut goes on. Without one the form just stays full.
    LaunchedEffect(Unit) {
        val asked = nameFor ?: return@LaunchedEffect
        nameFor = null
        val waiting = AddDrafts.heldBySite.remove(site)
        val next = NameFirst.resume(asked, myName())
        if (next == NameFor.Resend && waiting != null) {
            // as it was sent (with its "update this one" choice); the name goes first, the save may still be on its way
            checking = true
            runCatching { GroupRepo.setName(context, myName()) }
            checking = false
            send(waiting, pushed = true)
        } else if (next == NameFor.Send && AddRules.errors(ItemRules.normal(draft)).isEmpty() && PhotoRules.canSend(draft.kind, photos.size)) {
            // from the start of "שלח": the duplicate question was not asked yet
            trySend()
        }
    }

    val name = catalogSite?.let { SiteText.title(it) } ?: ""
    val toName = if (name.isEmpty()) "" else stringResource(if (SitePageRules.hebrew(name)) R.string.site_page_to_he else R.string.site_page_to_latin, name)
    val currency = community.page?.currency
    Page(gap = 16.dp) {
        TopBar(stringResource(R.string.add_title, toName), { leave() })
        Txt(stringResource(R.string.add_what), 13.5f, color = Ink.Dim, weight = 700)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (k in listOf(ItemKind.FOOD, ItemKind.RENT, ItemKind.TIP, ItemKind.PARKING, ItemKind.FIX, ItemKind.PHOTO)) {
                ChoiceChip(stringResource(kindName(k)), draft.kind == k, { set(draft.copy(kind = k, updates = null)) })
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // the photos stay chosen when another kind is marked for a moment; they are sent only with "תמונה"
            if (draft.kind == ItemKind.PHOTO) PhotosField(
                photos, preparing,
                onGallery = { pickers.gallery(PhotoRules.room(photos.size)) },
                onCamera = { pickers.camera() },
                onRemove = { p -> PhotoDrafts.remove(context, site, p) },
            )
            for (f in AddRules.fields(draft.kind)) when (f) {
                AddField.NAME -> FormField(
                    stringResource(if (draft.kind.named) R.string.add_name_food else R.string.add_name_title), draft.name,
                    { set(draft.copy(name = it)) }, if (draft.kind.named) PlannerRules.NAME_MAX else PlannerRules.TITLE_MAX,
                    err(f), { touched = touched + f },
                )
                AddField.POINT -> WhereRow(
                    draft.point?.near?.takeIf { it.isNotEmpty() }, mapHere, { pickPoint() }, err(f),
                    load = whereLoad, percent = packPercent, wanted = wantPoint,
                )
                AddField.PRICE -> FormField(
                    priceLabel(draft.kind, currency), draft.price, { v -> set(draft.copy(price = v.filter { it.isDigit() })) }, 3,
                    err(f), { touched = touched + f }, number = true,
                )
                AddField.RATING -> RatingRow(draft.rating, { set(draft.copy(rating = it)); touched = touched + f }, err(f))
                AddField.DETAIL -> FormField(
                    stringResource(if (draft.kind.named) R.string.add_order else R.string.add_detail), draft.detail,
                    { set(draft.copy(detail = it)) }, if (draft.kind.named) PlannerRules.ORDER_MAX else PlannerRules.DETAIL_MAX,
                    err(f), { touched = touched + f }, lines = 4,
                )
            }
        }
        community.page?.points?.takeIf { it > 0 }?.let { Txt(stringResource(R.string.add_points, it), 14f, color = Ink.GoodText, weight = 700) }
        PartnerJoinLink(onClick = { state.go(Dest.Partner) })
        message?.let { Txt(it, 14f, color = Ink.Bad, weight = 700) }
        PrimaryButton(
            stringResource(if (busy) R.string.add_sending else R.string.add_send), { trySend() },
            enabled = !busy && !preparing && errors.isEmpty() && PhotoRules.canSend(draft.kind, photos.size),
            height = 56.dp, textSize = 17f, arrow = false,
        )
        if (group.myName.isNotEmpty()) Txt(stringResource(R.string.add_credit, group.myName), 13f, color = Ink.Dim)
        Txt(stringResource(R.string.add_explain), 12.5f, color = Ink.Dim, line = 19f)
    }

    PackAskDialogs(packAsk)
    if (picking) SpotPickDialog(spots, { s ->
        picking = false
        set(draft.copy(point = AddPoint(s.lat, s.lon, spotName(s))))
        touched = touched + AddField.POINT
    }, { picking = false; touched = touched + AddField.POINT })
    if (leaving) AskDialog(
        stringResource(R.string.add_leave_title), stringResource(R.string.add_keep), { leaving = false },
        stringResource(R.string.add_leave), { leaving = false; close() },
    ) {}
    dup?.let { d ->
        AskDialog(
            stringResource(R.string.add_dup_title, d.name), stringResource(R.string.add_dup_update),
            // the choice goes with this one send and is not kept in the draft: were the send to fail and the name or
            // the point then change, a different place would be sent as a replacement of this approved item
            { dup = null; send(draft.copy(updates = d.id)) },
            stringResource(R.string.add_dup_new), { dup = null; send(draft) },
            onOutside = { dup = null },
        ) { DialogText(stringResource(R.string.add_dup_body)) }
    }
}

/** The name a chosen spot gives the button: the lift, run or place. */
private fun spotName(s: MapSpot): String = s.name

private fun kindName(k: ItemKind): Int = when (k) {
    ItemKind.FOOD -> R.string.add_kind_food
    ItemKind.RENT -> R.string.add_kind_rent
    ItemKind.TIP -> R.string.add_kind_tip
    ItemKind.PARKING -> R.string.add_kind_parking
    ItemKind.FIX -> R.string.add_kind_fix
    ItemKind.PHOTO -> R.string.add_kind_photo
}

@Composable
private fun priceLabel(kind: ItemKind, currency: String?): String =
    if (currency == null) stringResource(if (kind == ItemKind.FOOD) R.string.add_price_food_bare else R.string.add_price_rent_bare)
    else stringResource(if (kind == ItemKind.FOOD) R.string.add_price_food else R.string.add_price_rent, currency)

@Composable
private fun errorTexts(): Map<AddError, String> = mapOf(
    AddError.NAME_LENGTH to stringResource(R.string.add_err_name),
    AddError.NAME_NO_LETTER to stringResource(R.string.add_err_name_letter),
    AddError.TITLE_LENGTH to stringResource(R.string.add_err_title),
    AddError.DETAIL_LENGTH to stringResource(R.string.add_err_detail),
    AddError.ORDER_LENGTH to stringResource(R.string.add_err_order),
    AddError.PRICE_RANGE to stringResource(R.string.add_err_price),
    AddError.RATING_NEEDED to stringResource(R.string.add_err_rating),
    AddError.POINT_NEEDED to stringResource(R.string.add_err_point),
)
