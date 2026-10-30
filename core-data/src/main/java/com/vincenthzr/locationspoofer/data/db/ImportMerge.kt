package com.vincenthzr.locationspoofer.data.db

/**
 * 数据包导入的**纯函数**合并逻辑（不碰 Room、不碰 Context，方便单测）。
 *
 * 幂等规则（saved_routes 与 collection_routes 一致）：
 * - 同名且几何（pointsJson）完全相同 ⇒ 视为同一条，跳过 —— 同一个包重复导入不产生重复数据；
 * - 同名但几何不同 ⇒ 视为两条不同路线，给导入的那条加后缀后照常插入；
 * - 不同名 ⇒ 照常插入。
 */
object ImportMerge {

    /** 导入路线的重名后缀；调用方可按当前语言传本地化文本 */
    const val DEFAULT_IMPORT_SUFFIX = " (import)"

    data class SavedRoutePlan(
        /** (incoming 列表里的原始下标, 改名/清主键后的待插入记录) */
        val toInsert: List<Pair<Int, SavedRouteEntity>>,
        val skipped: Int,
        val renamed: Int
    )

    fun planSavedRouteImport(
        existing: List<SavedRouteEntity>,
        incoming: List<SavedRouteEntity>,
        importSuffix: String = DEFAULT_IMPORT_SUFFIX
    ): SavedRoutePlan {
        // 以"名字 -> 已见几何集合"建索引（随处理进度累积）：同一批 incoming 里完全相同的两条
        // 同样会被跳过，不会堆出 "(import) 2"
        val geometryByName = HashMap<String, MutableSet<String>>()
        existing.forEach { geometryByName.getOrPut(it.name) { mutableSetOf() }.add(it.pointsJson) }
        val usedNames = existing.map { it.name }.toMutableSet()
        var skipped = 0
        var renamed = 0
        val toInsert = mutableListOf<Pair<Int, SavedRouteEntity>>()
        incoming.forEachIndexed { index, route ->
            val sameGeometry = geometryByName[route.name]?.contains(route.pointsJson) == true
            if (sameGeometry) {
                skipped++
                return@forEachIndexed
            }
            geometryByName.getOrPut(route.name) { mutableSetOf() }.add(route.pointsJson)
            var name = route.name
            if (name in usedNames) {
                name = route.name + importSuffix
                var counter = 2
                while (name in usedNames) {
                    name = route.name + importSuffix + " " + counter
                    counter++
                }
                renamed++
            }
            usedNames.add(name)
            toInsert.add(index to route.copy(id = 0, name = name))
        }
        return SavedRoutePlan(toInsert, skipped, renamed)
    }

    data class CollectionRoutePlan(
        /** (incoming 列表里的原始下标, 改名/清主键后的待插入记录)——样本按下标回挂 */
        val toInsert: List<Pair<Int, CollectionRouteRecord>>,
        val skipped: Int,
        val renamed: Int
    )

    fun planCollectionRouteImport(
        existing: List<CollectionRouteRecord>,
        incoming: List<CollectionRouteRecord>,
        importSuffix: String = DEFAULT_IMPORT_SUFFIX
    ): CollectionRoutePlan {
        val geometryByName = HashMap<String, MutableSet<String>>()
        existing.forEach { geometryByName.getOrPut(it.name) { mutableSetOf() }.add(it.pointsJson) }
        val usedNames = existing.map { it.name }.toMutableSet()
        var skipped = 0
        var renamed = 0
        val toInsert = mutableListOf<Pair<Int, CollectionRouteRecord>>()
        incoming.forEachIndexed { index, route ->
            val sameGeometry = geometryByName[route.name]?.contains(route.pointsJson) == true
            if (sameGeometry) {
                skipped++
                return@forEachIndexed
            }
            geometryByName.getOrPut(route.name) { mutableSetOf() }.add(route.pointsJson)
            var name = route.name
            if (name in usedNames) {
                name = route.name + importSuffix
                var counter = 2
                while (name in usedNames) {
                    name = route.name + importSuffix + " " + counter
                    counter++
                }
                renamed++
            }
            usedNames.add(name)
            toInsert.add(index to route.copy(id = 0, name = name))
        }
        return CollectionRoutePlan(toInsert, skipped, renamed)
    }
}
