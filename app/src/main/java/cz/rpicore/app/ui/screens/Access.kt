package cz.rpicore.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.rpicore.app.core.i18n.I18n.raw
import cz.rpicore.app.core.json.*
import cz.rpicore.app.core.model.Perm
import cz.rpicore.app.core.model.Role
import cz.rpicore.app.ui.*
import cz.rpicore.app.ui.components.*
import cz.rpicore.app.ui.guard.Checkbox
import cz.rpicore.app.ui.guard.FilterChip
import cz.rpicore.app.ui.guard.OutlinedButton
import cz.rpicore.app.ui.guard.TextButton
import cz.rpicore.app.ui.i18n.Icon
import cz.rpicore.app.ui.i18n.Text
import cz.rpicore.app.ui.i18n.tr
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** Zařízení, které se už někdy připojilo. [perms] platí jen s rolí Vlastní. */
internal data class Device(val ip: String, val role: Role, val perms: List<String>, val label: String, val lastSeen: String?, val count: Int)

/** Role a zařízení na serveru (`GET /api/acl`). */
internal data class Access(
    val mode: String,
    /** Roli dostane zařízení, které přijde poprvé. */
    val newRole: Role,
    val roles: Map<Role, List<String>>,
    /** Role, které už někdo upravil. */
    val changed: Set<Role>,
    val devices: List<Device>,
    /** Která oprávnění jdou dát jen pro jeden modul. */
    val scopes: Map<String, List<String>>,
) {
    /** Zaškrtávací políčko; [fixed] = samo změnit nejde. */
    data class Box(val on: Boolean, val fixed: Boolean)

    val hasAdmin get() = devices.any { it.role == Role.ADMIN }

    /** Co smí zařízení [d]; null = přijde poprvé. */
    fun rights(d: Device?) = if (d?.role == Role.CUSTOM) d.perms else roles[d?.role ?: newRole].orEmpty()

    /** Dostane se zařízení [ip] na stránku Přístup? Dokud není žádný admin, smí tam každý přihlášený. */
    fun opens(ip: String?) = mode != "acl" || !hasAdmin || Perm.allows(rights(devices.firstOrNull { it.ip == ip }), Perm.ADMIN)

    /** Políčko oprávnění [perm] v seznamu [have]; [role] = je to seznam role. */
    fun box(have: List<String>, perm: String, role: Role? = null): Box {
        val on = Perm.allows(have, perm)
        val own = perm in have || ':' in perm && perm.substringBefore(':') in have
        return Box(on, on && !own || role == Role.ADMIN && perm == Perm.ADMIN)
    }

    /** Seznam [have] po zaškrtnutí nebo zrušení [perm]. Z oprávnění pro všechny moduly jde vzít jen jeden. */
    fun with(have: List<String>, perm: String, on: Boolean): List<String> {
        val right = perm.substringBefore(':')
        val module = perm.substringAfter(':', "")
        val rest = have - perm
        return when {
            on -> (if (module.isEmpty()) rest.filterNot { it.startsWith("$right:") } else rest) + perm
            module.isNotEmpty() && right in rest -> rest - right + scopes.filter { (m, s) -> m != module && right in s }.map { "$right:${it.key}" }
            else -> rest
        }
    }

    companion object {
        /** Null = starší server, který role nemá. */
        fun parse(o: JsonObject): Access? {
            val roles = o["roles"].obj ?: return null
            val meta = o["meta"].obj
            return Access(meta?.get("mode").str ?: "acl", Role.of(meta?.get("default_role").str) ?: Role.DEFAULT,
                roles.entries.mapNotNull { (k, v) -> Role.of(k)?.let { it to v["perms"].strings() } }.toMap(),
                roles.entries.filter { it.value["changed"].bool == true }.mapNotNull { Role.of(it.key) }.toSet(),
                o["entries"].objects().map { Device(it["ip"].str.orEmpty(), Role.of(it["role"].str) ?: Role.DEFAULT, it["perms"].strings(), it["label"].str.orEmpty(), it["last_seen"].str, it["count"].int ?: 0) },
                o["scopes"].obj.orEmpty().mapValues { it.value.strings() })
        }
    }
}

/**
 * Stav na obrazovce, který se mění hned a ukládá se až potom. Načtený ze serveru se ukáže, jen když se mezitím nic
 * nezměnilo: jinak by rychle zadané změny na chvíli zmizely a ta další by vycházela z neúplného stavu.
 */
internal class Edited<T>(first: T, private val load: suspend () -> T) {
    var value by mutableStateOf(first); private set
    private var onServer = first
    private val saving = HashSet<Any>()
    private var changes = 0
    private var refused = false

    fun change(key: Any, to: T) { value = to; saving += key; changes++ }

    /** Změna [key] se uložila, nebo ji server nepřijal ([ok]). */
    suspend fun done(key: Any, ok: Boolean) {
        saving -= key
        if (!ok) refused = true
        if (saving.isNotEmpty()) return
        if (refused) { value = onServer; refused = false }
        val at = changes
        val now = try { load() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return }
        if (at == changes) { value = now; onServer = now }
    }
}

private val GROUPS = listOf(
    "Kamera" to listOf(Perm.VIEW_STREAM, Perm.TALK, Perm.RECORDING, Perm.SNAPSHOT, Perm.MOTION, Perm.FILES_VIEW, Perm.FILES),
    "Domácnost" to listOf(Perm.FEEDER, Perm.CAST), "Raspberry Pi" to listOf(Perm.LOGS, Perm.SYSTEM, Perm.CONSOLE), "Správa" to listOf(Perm.ADMIN))
private val COLUMNS = listOf(Perm.READ to "Vidět", Perm.CONFIG to "Nastavení", Perm.MODULES to "Ovládat")
private const val LOSE_ACCESS = "Tahle stránka se ti může zamknout. Vrátit to pak půjde jen ze zařízení s rolí Admin."

/** Oprávnění [perms] slovy; u těch jen pro některé moduly i pro které. */
internal fun rightsText(perms: Collection<String>) = raw(Perm.ALL.mapNotNull { p ->
    val only = perms.filter { it.startsWith("$p:") }.map { tr(Pages.moduleTitle(it.substringAfter(':'))) }.sorted()
    if (p in perms) tr(Perm.label(p)) else if (only.isNotEmpty()) tr(Perm.label(p)) + " (${only.joinToString()})" else null
}.joinToString())

@Composable
fun AclScreen() {
    val g = LocalGraph.current
    val s by g.server.status.collectAsStateWithLifecycle()
    val actions = rememberActions()
    val confirm = rememberConfirm()
    if (s?.can(Perm.ADMIN) == false) { LockedCard(Perm.ADMIN); return }
    val load = rememberLoad("acl") { g.api.acl().obj ?: JsonObject(emptyMap()) }
    val d = load.data ?: run { load.error?.let { ErrorCard(it) { load.reload() } } ?: Loading(); return }
    val scope = rememberCoroutineScope()
    val edited = remember { Access.parse(d)?.let { first -> Edited(first) { Access.parse(g.api.acl().obj!!)!! } } }
        ?: run { Note("Role a oprávnění umí až novější verze RPIcore. Aktualizuj server.", NoteKind.WARN); return }
    val a = edited.value
    val myIp = s?.clientIp

    fun save(op: String, what: Any?, body: Map<String, Any?>, to: Access) {
        val key = "acl:$op:$what"
        edited.change(key, to)
        fun done(ok: Boolean) { scope.launch { edited.done(key, ok) } }
        actions.latest(key, body, "Uloženo", refresh = true, onDone = { done(true) }, onFail = { done(false) }) { g.api.aclPost(op, it) }
    }
    /** Změna na [to]; kdyby si tím tohle zařízení zamklo tuhle stránku, nejdřív se zeptá. */
    fun ask(to: Access, go: () -> Unit) = if (a.opens(myIp) && !to.opens(myIp)) confirm.ask("Odebrat přístup svému zařízení?", LOSE_ACCESS, action = go) else go()

    if (a.mode == "acl" && !a.hasAdmin) Note("Zatím není žádná admin IP – dokud ji nenastavíš, má každý přihlášený plný přístup. Nastav níže své zařízení (označené „ty“) jako Admin.", NoteKind.WARN)
    SectionCard("Režim přístupu", Icons.Default.Lock) {
        listOf(Triple("acl", "IP oprávnění", "Role podle IP adresy; admin IP nepotřebuje heslo."), Triple("login_only", "Jen heslo", "Každý se musí přihlásit, pak má plný přístup."),
            Triple("open", "Otevřeno", "Bez hesla – jen do důvěryhodné sítě!")).forEach { (v, l, about) ->
            ListRow(l, about, leading = { RadioButton(a.mode == v, null) }, onClick = {
                val to = a.copy(mode = v)
                fun set() = save("meta", "meta", mapOf("mode" to v, "default_role" to a.newRole.id), to)
                if (v == "open" && v != a.mode) confirm.ask("Režim „Otevřeno“?", "Pustí do panelu kohokoli bez hesla. Opravdu?") { set() }
                else if (v != a.mode) ask(to) { set() }
            })
        }
        if (a.mode == "acl") Choice("Role pro nová zařízení", Role.entries.filter { it != Role.CUSTOM || a.newRole == it }.map { it to it.label }, a.newRole) { r ->
            fun set() = save("meta", "meta", mapOf("mode" to a.mode, "default_role" to r.id), a.copy(newRole = r))
            if (r == Role.ADMIN) confirm.ask("Admin pro nové IP?", "Role Admin pro novou IP pustí kohokoli z nové adresy bez hesla.") { set() } else set()
        }
    }
    if (a.mode == "acl") {
        RolesCard(a, onReset = { r ->
            confirm.ask("Vrátit této roli původní oprávnění?", danger = false) { save("role", r, mapOf("role" to r.id, "perms" to null), a) }
        }) { r, perms ->
            val to = a.copy(roles = a.roles + (r to perms), changed = if (r == Role.DEFAULT) a.changed else a.changed + r)
            ask(to) { save("role", r, mapOf("role" to r.id, "perms" to perms), to) }
        }
        SectionCard("Zařízení podle IP", Icons.Default.People) {
            if (a.devices.isEmpty()) Empty("Zatím žádné IP")
            a.devices.forEach { dev ->
                key(dev.ip) {
                    DeviceEntry(a, dev, me = dev.ip == myIp, onSet = { new ->
                        val to = a.copy(devices = a.devices.map { if (it.ip == new.ip) new else it })
                        ask(to) {
                            save("set", new.ip, mapOf("ip" to new.ip, "role" to new.role.id) + if (new.role == Role.CUSTOM) mapOf("perms" to new.perms) else emptyMap(), to)
                        }
                    }, onLabel = { l ->
                        save("label", dev.ip, mapOf("ip" to dev.ip, "label" to l), a.copy(devices = a.devices.map { if (it.ip == dev.ip) it.copy(label = l) else it }))
                    }, onDelete = {
                        // vlastní zařízení se vrátí jako nové
                        val to = a.copy(devices = a.devices - dev)
                        confirm.ask("Smazat adresu ${raw(dev.ip)} ze seznamu?", if (a.opens(myIp) && !to.opens(myIp)) LOSE_ACCESS else "") { save("delete", dev.ip, mapOf("ip" to dev.ip), to) }
                    })
                }
            }
        }
    }
    confirm.Dialog()
}

@Composable
private fun RolesCard(a: Access, onReset: (Role) -> Unit, onChange: (Role, List<String>) -> Unit) {
    var role by rememberSaveable { mutableStateOf(Role.READ) }
    val perms = a.roles[role].orEmpty()
    SectionCard("Role", Icons.Default.Badge) {
        Flow { listOf(Role.READ, Role.EDITOR, Role.ADMIN, Role.DEFAULT).forEach { r -> FilterChip(r == role, { role = r }, { Text(r.label) }) } }
        Text(role.about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        key(role) { RightsEditor(a, perms, role) { onChange(role, it) } }
        if (role in a.changed) OutlinedButton(onClick = { onReset(role) }) { Icon(Icons.Default.Refresh, null); Gap(); Text("Obnovit výchozí") }
    }
}

/** Zaškrtávací políčka pro oprávnění [have]; [role] = patří roli, null = jen jednomu zařízení. */
@Composable
private fun RightsEditor(a: Access, have: List<String>, role: Role?, onChange: (List<String>) -> Unit) {
    val modules = remember(a.scopes) {
        val order = Pages.all.mapNotNull { it.module }
        a.scopes.keys.sortedWith(compareBy({ order.indexOf(it).let { i -> if (i < 0) order.size else i } }, { it }))
    }
    var open by rememberSaveable { mutableStateOf(have.any { ':' in it }) }
    val cell = Modifier.width(68.dp)
    @Composable
    fun ModuleRow(name: String, module: String?) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f), style = if (module == null) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
        COLUMNS.forEach { (right, title) ->
            Box(cell, contentAlignment = Alignment.Center) {
                if (module == null || right in a.scopes[module].orEmpty()) {
                    val perm = if (module == null) right else "$right:$module"
                    val b = a.box(have, perm, role)
                    val label = raw(tr(title) + ", " + tr(name))
                    Checkbox(b.on, { onChange(a.with(have, perm, it)) }, Modifier.semantics { contentDescription = tr(label) }, enabled = !b.fixed)
                } else Text("–", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Text("Modul", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            COLUMNS.forEach { (_, t) -> Text(t, cell, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        ModuleRow("Všechny moduly", null)
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable { open = !open }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (open) "Skrýt jednotlivé moduly" else "Nastavit zvlášť pro jednotlivé moduly", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = MaterialTheme.colorScheme.primary)
        }
        Reveal(open) { Column {
            modules.forEach { ModuleRow(Pages.moduleTitle(it), it) }
            Text("– = tahle nastavení potřebují Terminál a příkazy", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
    }
    GROUPS.forEach { (title, perms) ->
        Text(title, style = MaterialTheme.typography.labelLarge)
        Flow {
            perms.forEach { p ->
                val b = a.box(have, p, role)
                FilterChip(b.on, { onChange(a.with(have, p, !b.on)) }, { Text(Perm.label(p)) }, enabled = !b.fixed,
                    leadingIcon = if (b.on) ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }) else null)
            }
        }
    }
    Note("Nastavení nezahrnuje složky, piny, příkazy, VPN, hotspot, Sambu, tunel a vývoj. Ty mění jen ten, kdo má Terminál a příkazy, protože se spouštějí s právy správce. " +
        "Zašedlé zaškrtnuté je součástí jiného zapnutého oprávnění.")
}

@Composable
private fun DeviceEntry(a: Access, d: Device, me: Boolean, onSet: (Device) -> Unit, onLabel: (String) -> Unit, onDelete: () -> Unit) {
    var label by remember(d.label) { mutableStateOf(d.label) }
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable { open = !open }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (me) Icons.Default.Star else Icons.Default.Public, null, tint = if (me) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (d.label.isBlank()) Mono(raw(d.ip)) else Text(raw(d.label), style = MaterialTheme.typography.bodyLarge)
                    if (me) { Spacer(Modifier.width(6.dp)); Badge("ty") }
                }
                if (d.label.isNotBlank()) Mono(raw(d.ip))
                Text("${fmtDate(d.lastSeen)} · ${d.count}×", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Badge(d.role.label, if (d.role == Role.ADMIN) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, if (open) "Sbalit" else "Rozbalit", Modifier.padding(start = 8.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) {
            Field("Popis", label, { label = it }, placeholder = "např. můj mobil")
            if (label != d.label) TextButton(onClick = { onLabel(label) }) { Text("Uložit popis") }
            Choice("Role", Role.entries.sortedBy { ROLE_ORDER.indexOf(it) }.map { it to it.label }, d.role) { r ->
                // vlastní oprávnění začínají tím, co zařízení smělo dosud
                if (r != d.role) onSet(d.copy(role = r, perms = if (r == Role.CUSTOM && d.perms.isEmpty()) a.rights(d) - Perm.ADMIN else d.perms))
            }
            Text(d.role.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (d.role == Role.CUSTOM) RightsEditor(a, d.perms, null) { onSet(d.copy(perms = it)) }
            TextButton(onClick = onDelete) { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error); Gap(); Text("Smazat", color = MaterialTheme.colorScheme.error) }
        }
        Divider()
    }
}

private val ROLE_ORDER = listOf(Role.DEFAULT, Role.READ, Role.EDITOR, Role.ADMIN, Role.CUSTOM)
