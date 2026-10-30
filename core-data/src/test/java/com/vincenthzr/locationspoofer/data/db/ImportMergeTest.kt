package com.vincenthzr.locationspoofer.data.db

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [ImportMerge] 幂等规则测试：同一个数据包重复导入不得产生重复数据。
 */
class ImportMergeTest {

    private fun savedRoute(id: Long, name: String, pointsJson: String) =
        SavedRouteEntity(id = id, name = name, pointsJson = pointsJson)

    private fun collectionRoute(id: Long, name: String, pointsJson: String) =
        CollectionRouteRecord(id = id, name = name, pointsJson = pointsJson)

    // ---- saved_routes ----

    @Test fun savedRoute_sameNameSameGeometry_isSkipped() {
        val existing = listOf(savedRoute(1, "晨跑", """[{"lat":30.0,"lng":120.0}]"""))
        val incoming = listOf(savedRoute(0, "晨跑", """[{"lat":30.0,"lng":120.0}]"""))
        val plan = ImportMerge.planSavedRouteImport(existing, incoming)
        assertEquals(0, plan.toInsert.size)
        assertEquals(1, plan.skipped)
        assertEquals(0, plan.renamed)
    }

    @Test fun savedRoute_sameNameDifferentGeometry_isRenamed() {
        val existing = listOf(savedRoute(1, "晨跑", """[{"lat":30.0,"lng":120.0}]"""))
        val incoming = listOf(savedRoute(0, "晨跑", """[{"lat":31.0,"lng":121.0}]"""))
        val plan = ImportMerge.planSavedRouteImport(existing, incoming)
        assertEquals(1, plan.toInsert.size)
        assertEquals(0, plan.toInsert[0].first) // 保留原始下标，供样本回挂
        assertEquals("晨跑 (import)", plan.toInsert[0].second.name)
        assertEquals(0, plan.toInsert[0].second.id) // 主键清零，插入时重新分配
        assertEquals(1, plan.renamed)
    }

    @Test fun savedRoute_newName_isInsertedAsIs() {
        val incoming = listOf(savedRoute(0, "夜跑", "[]"))
        val plan = ImportMerge.planSavedRouteImport(emptyList(), incoming)
        assertEquals(listOf("夜跑"), plan.toInsert.map { it.second.name })
        assertEquals(listOf(0), plan.toInsert.map { it.first })
        assertEquals(0, plan.skipped)
    }

    @Test fun savedRoute_importedTwice_doesNotDuplicate() {
        val existing = listOf(savedRoute(1, "晨跑", """[{"lat":30.0,"lng":120.0}]"""))
        val incoming = listOf(savedRoute(0, "晨跑", """[{"lat":30.0,"lng":120.0}]"""))
        // 第一次导入后库里多出 "晨跑 (import)"；第二次导入同名同几何仍应跳过
        val afterFirst = existing + savedRoute(2, "晨跑 (import)", """[{"lat":31.0,"lng":121.0}]""")
        val plan = ImportMerge.planSavedRouteImport(afterFirst, incoming)
        assertEquals(0, plan.toInsert.size)
        assertEquals(1, plan.skipped)
    }

    @Test fun savedRoute_secondCollisionGetsCounter() {
        val existing = listOf(
            savedRoute(1, "晨跑", "a"),
            savedRoute(2, "晨跑 (import)", "b"),
            savedRoute(3, "晨跑 (import) 2", "c")
        )
        val incoming = listOf(savedRoute(0, "晨跑", "d"))
        val plan = ImportMerge.planSavedRouteImport(existing, incoming)
        assertEquals("晨跑 (import) 3", plan.toInsert.single().second.name)
    }

    @Test fun savedRoute_incomingDuplicatesAmongThemselvesAreHandled() {
        val incoming = listOf(
            savedRoute(0, "环线", "x"),
            savedRoute(0, "环线", "x") // 同一批里完全相同的两条：第二条同样几何 → 跳过
        )
        val plan = ImportMerge.planSavedRouteImport(emptyList(), incoming)
        assertEquals(1, plan.toInsert.size)
        assertEquals(1, plan.skipped)
    }

    // ---- collection_routes ----

    @Test fun collectionRoute_sameNameSameGeometry_isSkipped() {
        val existing = listOf(collectionRoute(1, "操场", """[{"lat":30.0,"lng":120.0}]"""))
        val incoming = listOf(collectionRoute(0, "操场", """[{"lat":30.0,"lng":120.0}]"""))
        val plan = ImportMerge.planCollectionRouteImport(existing, incoming)
        assertEquals(0, plan.toInsert.size)
        assertEquals(1, plan.skipped)
    }

    @Test fun collectionRoute_sameNameDifferentGeometry_isRenamed() {
        val existing = listOf(collectionRoute(1, "操场", "a"))
        val incoming = listOf(collectionRoute(0, "操场", "b"))
        val plan = ImportMerge.planCollectionRouteImport(existing, incoming)
        assertEquals("操场 (import)", plan.toInsert.single().second.name)
    }
}
