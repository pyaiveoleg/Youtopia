package org.youtopia

import com.badlogic.gdx.Gdx
import ktx.app.KtxGame
import ktx.app.KtxScreen
import ktx.async.KtxAsync
import org.youtopia.data.Tribe
import org.youtopia.passandplay.PassAndPlayCoordinator
import org.youtopia.passandplay.PassAndPlaySave
import org.youtopia.server.zipline.initialiseServerBundles
import org.youtopia.utils.getFileHandle

class Main : KtxGame<KtxScreen>() {
    override fun create() {
        KtxAsync.initiate()

        initialiseServerBundles()

        addScreen(MainMenuScreen(this))
        setScreen<MainMenuScreen>()
    }

    internal fun startSandbox() {
        replaceGameScreen { GameScreen(this, isPassAndPlay = false) }
    }

    /** "Pass and Play" on the main menu opens the setup screen, not the game directly. */
    internal fun startPassAndPlay() {
        if (containsScreen<PassAndPlaySetupScreen>()) {
            getScreen<PassAndPlaySetupScreen>().dispose()
            removeScreen<PassAndPlaySetupScreen>()
        }
        addScreen(PassAndPlaySetupScreen(this))
        setScreen<PassAndPlaySetupScreen>()
    }

    /** Actually start the pass-and-play game with the parameters chosen on the setup screen. */
    internal fun beginPassAndPlay(sideSize: Int, p1Tribe: Tribe, p2Tribe: Tribe) {
        replaceGameScreen {
            GameScreen(
                this,
                isPassAndPlay = true,
                mapSide = sideSize,
                p1Tribe = p1Tribe,
                p2Tribe = p2Tribe,
            )
        }
        if (containsScreen<PassAndPlaySetupScreen>()) {
            getScreen<PassAndPlaySetupScreen>().dispose()
            removeScreen<PassAndPlaySetupScreen>()
        }
    }

    /** Resume a saved pass-and-play game. */
    internal fun resumePassAndPlay(save: PassAndPlaySave) {
        replaceGameScreen { GameScreen(this, isPassAndPlay = true, savedGame = save) }
    }

    internal fun openMainMenu() {
        setScreen<MainMenuScreen>()
        if (containsScreen<GameScreen>()) {
            getScreen<GameScreen>().dispose()
            removeScreen<GameScreen>()
        }
        if (containsScreen<TechTreeScreen>()) {
            getScreen<TechTreeScreen>().dispose()
            removeScreen<TechTreeScreen>()
        }
        if (containsScreen<PassAndPlaySetupScreen>()) {
            getScreen<PassAndPlaySetupScreen>().dispose()
            removeScreen<PassAndPlaySetupScreen>()
        }
    }

    internal fun openTechTree(coordinator: PassAndPlayCoordinator) {
        if (containsScreen<TechTreeScreen>()) {
            getScreen<TechTreeScreen>().dispose()
            removeScreen<TechTreeScreen>()
        }
        addScreen(TechTreeScreen(this, coordinator))
        setScreen<TechTreeScreen>()
    }

    internal fun closeTechTree() {
        if (!containsScreen<GameScreen>()) return
        setScreen<GameScreen>()
        if (containsScreen<TechTreeScreen>()) {
            getScreen<TechTreeScreen>().dispose()
            removeScreen<TechTreeScreen>()
        }
    }

    private inline fun replaceGameScreen(factory: () -> GameScreen) {
        if (containsScreen<GameScreen>()) {
            getScreen<GameScreen>().dispose()
            removeScreen<GameScreen>()
        }
        addScreen(factory())
        setScreen<GameScreen>()
    }

    private fun initialiseServerBundles() {
        // Prefer the documented external MODS folder so users can drop mod bundles in. On
        // Android 13+ with targetSdk 34, however, scoped storage blocks `/storage/emulated/0/MODS`
        // unless we request MANAGE_EXTERNAL_STORAGE — in that case mkdirs() silently fails,
        // exists() returns false, and the server's `FileSystem.SYSTEM.list(<path>)` would throw
        // `FileNotFoundException`, crashing the app before any screen renders. Fall back to
        // private internal storage (always writable) so the default server bundle still loads.
        val externalMods = getFileHandle("MODS").also { handle ->
            runCatching {
                if (!handle.exists() || !handle.isDirectory) {
                    handle.delete()
                    handle.mkdirs()
                }
            }
        }
        val safeMods = if (externalMods.exists() && externalMods.isDirectory) {
            externalMods
        } else {
            Gdx.files.local("MODS").also { if (!it.exists()) it.mkdirs() }
        }
        runCatching { initialiseServerBundles(safeMods.file().absolutePath) }
            .onFailure { Gdx.app.error("Main", "initialiseServerBundles failed; running without mods", it) }
    }
}
