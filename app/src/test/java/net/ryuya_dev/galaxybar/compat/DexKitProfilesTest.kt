package net.ryuya_dev.galaxybar.compat

import net.ryuya_dev.galaxybar.compat.DexKitEngine.strings
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DexKitProfilesTest {
    // v0.7.60 の実効照合条件を宣言順で記録。重複するキーも宣言ごとに検査する。
    private val original = mapOf(
        "com.android.systemui/36" to "34b52d7d9c567dc7a3988402cb7d6a5cdc912e17c5790242e0f97b0caecceb18",
        "com.android.systemui/37" to "cc51e1c3c8b56377bfb8cad160cf6736167cf7bcfb815de883fbcd95142dd1e9",
        "com.sec.android.app.launcher/36" to "9e6df074688dd6de44a458811937345d1ec5259970c8e1b33660bac85c0f7ae6",
        "com.sec.android.app.launcher/37" to "cfe52d26d7560abf9843b6d4b99fef493f4f46cd9213a3ab19a94aac5312825e",
    )

    private fun JSONObject.objects(key: String): List<JSONObject> {
        val values = getJSONArray(key)
        return List(values.length()) { values.getJSONObject(it) }
    }

    @Test
    fun everyOriginalMemberRetainsItsExactAndSemanticMatchConditions() {
        val text = checkNotNull(javaClass.getResourceAsStream("/oneui-dexkit-profiles.json"))
            .bufferedReader().use { it.readText() }
        assertEquals(DexKitConfig.PROFILE_HASH, GenerationStore.digest(text))
        val catalog = JSONObject(text)
        assertEquals(1, catalog.getInt("schema"))
        val profiles = catalog.objects("profiles")
        assertEquals(original.size, profiles.size)
        val seen = mutableSetOf<String>()
        var methodCount = 0
        var fieldCount = 0
        for (profile in profiles) {
            val id = profile.getString("package") + "/" + profile.getInt("sdk")
            assertTrue(seen.add(id))
            val classes = profile.objects("classes")
            val keys = classes.flatMap { it.objects("methods") }.map { it.getString("key") }.toSet()
            val rows = mutableListOf<String>()
            fun row(vararg values: Any) {
                rows += values.joinToString("\t") {
                    if (it is Collection<*>) it.joinToString("\u001f") else it.toString()
                }
            }
            for (owner in classes) {
                row(owner.getString("name"), owner.getString("super"), owner.strings("anchors"))
                for (method in owner.objects("methods")) {
                    methodCount++
                    val name = method.getString("name")
                    assertTrue(method.getString("ops").isEmpty() && method.strings("invokes").isEmpty())
                    val exact = DexKitEngine.methodRule(method, true)
                    assertTrue(exact.matches(name, { error("文字列参照") }, { error("命令参照") }, { error("呼出参照") }))
                    assertFalse(exact.matches("!$name", { emptyList() }, { "" }, { emptyList() }))
                    val rule = DexKitEngine.methodRule(method, false)
                    val anchors = method.strings("anchors")
                    assertEquals(
                        rule.name != null || anchors.isNotEmpty(),
                        rule.matches(name, { anchors }, { error("不要な命令参照") }, { error("不要な呼出参照") }),
                    )
                    assertEquals(anchors.isNotEmpty(), rule.matches("!$name", { anchors }, { "" }, { emptyList() }))
                    assertFalse(rule.matches("!$name", { emptyList() }, { "" }, { emptyList() }))
                    row(method.getString("key"), name, method.getBoolean("static"), method.strings("params"),
                        method.getString("returns"), rule.name.orEmpty(), rule.anchors, rule.ops, rule.invokes)
                }
                for (field in owner.objects("fields")) {
                    fieldCount++
                    val name = field.getString("name")
                    val exact = DexKitEngine.fieldRule(field, true) { error("不要な参照解決") }
                    assertTrue(exact.matches(name, { error("読取参照") }, { error("書込参照") }))
                    assertFalse(exact.matches("!$name", { emptyList() }, { emptyList() }))
                    val readers = field.strings("readers")
                    val writers = field.strings("writers")
                    assertTrue(keys.containsAll(readers + writers))
                    val rule = DexKitEngine.fieldRule(field, false) { it.takeIf(keys::contains) }
                    val byAccess = readers.isNotEmpty() || writers.isNotEmpty()
                    assertEquals(byAccess, rule.matches("!$name", { readers }, { writers }))
                    assertEquals(rule.name != null, rule.matches(name, { emptyList() }, { emptyList() }))
                    assertFalse(rule.matches("!$name", { emptyList() }, { emptyList() }))
                    row(field.getString("key"), name, field.getBoolean("static"), field.getString("type"),
                        rule.name.orEmpty(), rule.readers.sorted(), rule.writers.sorted())
                }
            }
            assertEquals(id, original[id], GenerationStore.digest(rows.joinToString("\n")))
        }
        assertEquals(original.keys, seen)
        assertEquals(666, methodCount)
        assertEquals(498, fieldCount)
    }

    @Test
    fun futureProfilesCanStillUseOpcodeAndAccessEvidence() {
        val method = JSONObject("""{"name":"x","anchors":[],"ops":"hash","invokes":["callee"]}""")
        val rule = DexKitEngine.methodRule(method, false)
        assertTrue(rule.matches("y", { emptyList() }, { "hash" }, { listOf("callee") }))
        assertFalse(rule.matches("y", { emptyList() }, { "hash" }, { emptyList() }))
        assertFalse(rule.matches("y", { emptyList() }, { "other" }, { listOf("callee") }))
        val field = JSONObject("""{"name":"x","readers":["a","unknown"],"writers":["b"]}""")
        val access = DexKitEngine.fieldRule(field, false) { mapOf("a" to "read", "b" to "write")[it] }
        assertTrue(access.matches("z", { listOf("read") }, { listOf("write") }))
        assertFalse(access.matches("z", { listOf("read") }, { emptyList() }))
    }
}
