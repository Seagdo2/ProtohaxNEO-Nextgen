package dev.sora.relay.cheat.module

import dev.sora.relay.cheat.module.impl.combat.*
import dev.sora.relay.cheat.module.impl.misc.*
import dev.sora.relay.cheat.module.impl.movement.*
import dev.sora.relay.cheat.module.impl.visual.*
import dev.sora.relay.cheat.module.impl.lumina.*
import dev.sora.relay.cheat.module.impl.solstice.*
import dev.sora.relay.game.GameSession

class ModuleManager(private val session: GameSession) {

    val modules = mutableListOf<CheatModule>()

    fun registerModule(module: CheatModule) {
		module.session = session
		module.moduleManager = this
        modules.add(module)
        module.register(session.eventManager)
    }

    fun init() {
		// ArrayList HUD 必须最先注册：后续任意模块初始化失败也不会导致叠加层拿不到模块列表
		registerModule(ModuleArrayList())

		registerModule(ModuleClickTP())
		registerModule(ModuleAntiKick())
		registerModule(ModuleTextSpoof())
		registerModule(ModuleTeams)
		registerModule(ModuleAntiBot)
		registerModule(ModuleInfiniteAura())
		registerModule(ModuleTPFly())
		registerModule(ModuleGodMode())
		registerModule(ModuleCriticalHit())
		registerModule(ModuleNoFire())
		registerModule(ModuleSprint())
		registerModule(ModuleHUD())
        registerModule(ModuleFly())
        registerModule(ModuleVelocity())
        registerModule(ModuleKillAura())
        registerModule(ModuleSpammer())
        registerModule(ModuleBGM())
        registerModule(ModuleDisabler())
        registerModule(ModuleOpFightBot())
        registerModule(ModuleNoSkin())
        registerModule(ModuleDeviceSpoof())
        registerModule(ModuleResourcePackSpoof())
        registerModule(ModuleNoFall())
        registerModule(ModuleAntiBlind())
        registerModule(ModuleFastBreak())
        registerModule(ModuleBlink())
        registerModule(ModuleScaffold())
        registerModule(ModuleInventoryHelper())
		registerModule(ModuleAirJump())
		registerModule(ModuleClip())
		registerModule(ModuleNoHurtCam())
		registerModule(ModuleSurround())
		registerModule(ModuleCrystalAura())
		registerModule(ModuleHitEffect())
		registerModule(ModuleMiner())
		registerModule(ModuleSpeed())

		// Lumina category
		registerModule(LuminaAutoTotem())
		registerModule(LuminaAutoArmor())
		registerModule(LuminaAutoXP())
		registerModule(LuminaAntiAFK())
		registerModule(LuminaHaste())
		registerModule(LuminaAutoWalk())
		registerModule(LuminaHitbox())
		registerModule(LuminaDynamicIsland())

		// Solstice category
		registerModule(SolsticeNoFall())
		registerModule(SolsticeDisabler())
		registerModule(SolsticeScaffold())
		registerModule(SolsticeOreMiner())
		registerModule(SolsticeChestStealer())
		registerModule(SolsticeInventoryCleaner())
		registerModule(SolsticeKillAura())
		registerModule(SolsticeVelocity())
    }

	inline fun <reified T : CheatModule> getModule(t: Class<T>): T {
		return modules.filterIsInstance<T>().first()
	}
}
