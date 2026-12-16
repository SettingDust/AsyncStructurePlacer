package settingdust.async_structure_placer

import me.fzzyhmstrs.fzzy_config.annotations.Comment
import me.fzzyhmstrs.fzzy_config.api.ConfigApi
import me.fzzyhmstrs.fzzy_config.api.FileType
import me.fzzyhmstrs.fzzy_config.config.Config
import me.fzzyhmstrs.fzzy_config.config.ConfigGroup
import me.fzzyhmstrs.fzzy_config.validation.collection.ValidatedIdentifierMap
import me.fzzyhmstrs.fzzy_config.validation.minecraft.ValidatedIdentifier
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedInt
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedNumber
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedNumber.Companion.withIncrement
import net.minecraft.core.registries.Registries

internal class AsyncStructurePlacerConfig :
    Config(AsyncStructurePlacer.id("general")) {
    companion object {
        var instance = ConfigApi.registerAndLoadConfig(::AsyncStructurePlacerConfig)
    }

    var predicationGroup = ConfigGroup("predication")

    @Comment("""
        Define the default predication range for structures
    """)
    var defaultPredicationRange =
        ValidatedInt(16, 128, 1, ValidatedNumber.WidgetType.SLIDER).withIncrement(1)

    @Comment("""
        Define the predication range for specific structures
        This overrides the default predication range
    """)
    @ConfigGroup.Pop
    var predicationRange = ValidatedIdentifierMap.Builder<Int>()
        .keyHandler(ValidatedIdentifier.ofRegistryKey(Registries.STRUCTURE))
        .valueHandler(defaultPredicationRange)
        .build()

    override fun fileType() = FileType.JSON5
}








