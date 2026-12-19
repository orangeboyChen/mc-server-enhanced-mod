package com.nowcent.mc.component.prometheus

import com.mojang.logging.LogUtils

object PrometheusMetrics {

    private val logger = LogUtils.getLogger()

    fun collect(): String = buildString { appendLogisticsMetrics() }

    private fun StringBuilder.appendLogisticsMetrics() {
        try {
            val logisticsManagerClass = Class.forName(
                "com.simibubi.create.content.logistics.packagerLink.LogisticsManager"
            )

            val getSummaryMethod = logisticsManagerClass.getMethod(
                "getSummaryOfNetwork",
                java.util.UUID::class.java,
                Boolean::class.javaPrimitiveType
            )

            val networkIds = getActiveNetworkIds()
            if (networkIds.isEmpty()) {
                logger.debug("[PrometheusMetrics] No active logistics networks found")
                return
            }

            appendLine("# HELP minecraft_create_storage_item_count Total count of items in a Create mod logistics storage network")
            appendLine("# TYPE minecraft_create_storage_item_count gauge")

            for (networkId in networkIds) {
                try {
                    val summary = getSummaryMethod.invoke(null, networkId, false) ?: continue
                    val summaryClass = summary.javaClass

                    // Use getStacksByCount() for sorted results
                    val getStacksMethod = summaryClass.getMethod("getStacksByCount")
                    val stacks = getStacksMethod.invoke(summary) as? List<*> ?: continue

                    for (bigItemStack in stacks) {
                        if (bigItemStack == null) continue
                        val bigItemStackClass = bigItemStack.javaClass

                        val stackField = bigItemStackClass.getField("stack")
                        val countField = bigItemStackClass.getField("count")

                        val itemStack = stackField.get(bigItemStack)
                        val count = countField.getInt(bigItemStack)

                        val itemId = getItemRegistryName(itemStack) ?: continue
                        val itemName = getItemDisplayName(itemStack) ?: itemId

                        appendLine("minecraft_create_storage_item_count{network=\"$networkId\",item_id=\"$itemId\",item_name=\"$itemName\"} $count")
                    }
                } catch (e: Exception) {
                    logger.warn("[PrometheusMetrics] Error processing network $networkId: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        } catch (e: ClassNotFoundException) {
            logger.warn("[PrometheusMetrics] Create mod not found, skipping logistics metrics")
        } catch (e: Exception) {
            logger.warn("[PrometheusMetrics] Error collecting logistics metrics: ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getActiveNetworkIds(): Set<java.util.UUID> {
        return try {
            // Access Create.LOGISTICS.logisticsNetworks (public field)
            val createClass = Class.forName("com.simibubi.create.Create")
            val logisticsField = createClass.getField("LOGISTICS")
            val globalLogisticsManager = logisticsField.get(null)
                ?: run {
                    logger.warn("[PrometheusMetrics] LOGISTICS field is null")
                    return emptySet()
                }

            val networksField = globalLogisticsManager.javaClass.getField("logisticsNetworks")
            val networks = networksField.get(globalLogisticsManager) as? Map<java.util.UUID, *>
            if (networks == null) {
                logger.warn("[PrometheusMetrics] logisticsNetworks field is null")
                return emptySet()
            }
            logger.debug("[PrometheusMetrics] Found ${networks.size} logistics networks")
            networks.keys
        } catch (e: Exception) {
            logger.warn("[PrometheusMetrics] Error getting network IDs: ${e.javaClass.simpleName}: ${e.message}")
            emptySet()
        }
    }

    private fun getItemRegistryName(itemStack: Any): String? {
        return try {
            val getItemMethod = itemStack.javaClass.getMethod("getItem")
            val item = getItemMethod.invoke(itemStack)

            val builtInRegistriesClass = Class.forName("net.minecraft.core.registries.BuiltInRegistries")
            val itemRegistryField = builtInRegistriesClass.getField("ITEM")
            val itemRegistry = itemRegistryField.get(null)

            val getKeyMethod = itemRegistry.javaClass.getMethod("getKey", Any::class.java)
            val resourceLocation = getKeyMethod.invoke(itemRegistry, item)
            resourceLocation?.toString()
        } catch (e: Exception) {
            null
        }
    }

    private fun getItemDisplayName(itemStack: Any): String? {
        return try {
            // ItemStack.getHoverName() returns Component, then .getString() for plain text
            val getHoverNameMethod = itemStack.javaClass.getMethod("getHoverName")
            val component = getHoverNameMethod.invoke(itemStack)
            val getStringMethod = component.javaClass.getMethod("getString")
            getStringMethod.invoke(component)?.toString()
        } catch (e: Exception) {
            null
        }
    }
}
