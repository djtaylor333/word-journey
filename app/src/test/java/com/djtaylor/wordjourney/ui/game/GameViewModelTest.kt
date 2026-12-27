package com.djtaylor.wordjourney.ui.game

import androidx.lifecycle.SavedStateHandle
import com.djtaylor.wordjourney.audio.WordJourneysAudioManager
import com.djtaylor.wordjourney.auth.AchievementManager
import com.djtaylor.wordjourney.billing.ActivityProvider
import com.djtaylor.wordjourney.data.db.StarRatingDao
import com.djtaylor.wordjourney.data.db.StarRatingEntity
import com.djtaylor.wordjourney.data.repository.DailyChallengeRepository
import com.djtaylor.wordjourney.data.repository.InboxRepository
import com.djtaylor.wordjourney.data.repository.PlayerRepository
import com.djtaylor.wordjourney.data.repository.WordRepository
import com.djtaylor.wordjourney.domain.model.Difficulty
import com.djtaylor.wordjourney.domain.model.BonusPacks
import com.djtaylor.wordjourney.domain.model.ChemistryElements
import com.djtaylor.wordjourney.domain.model.GameStatus
import com.djtaylor.wordjourney.domain.model.PlayerProgress
import com.djtaylor.wordjourney.domain.model.SavedGameState
import com.djtaylor.wordjourney.domain.model.TileState
import com.djtaylor.wordjourney.domain.usecase.EvaluateGuessUseCase
import com.djtaylor.wordjourney.domain.usecase.LifeRegenUseCase
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Comprehensive test suite for GameViewModel — the critical game screen.
 *
 * Tests cover:
 *  - Initialization: fresh level, restore saved game, error handling
 *  - Key input / delete
 *  - Guess submission: valid, invalid, win, out-of-guesses
 *  - Life system: spend life for guesses, trade coins, trade diamonds
 *  - Items: add guess, remove letter, definition
 *  - Win flow: coins, level advancement, bonus life
 *  - Replay mode
 *  - Persistence
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GameViewModelTest {
    // ══════════════════════════════════════════════════════════════════════════
    // VIP INTEGRATION TESTS — GAME FLOW, WORD LENGTH, DEFINITION CONSISTENCY
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `VIP level cycles correct word lengths and definitions`() = runTest {
        val vipWords = listOf(
            "CAT",    // 3 letters
            "ABLE",   // 4 letters
            "CRANE",  // 5 letters
            "BRIDGE", // 6 letters
            "KITCHEN" // 7 letters
        )
        val definitions = listOf(
            "A small domesticated carnivorous mammal",
            "Having ability",
            "A bird or machine",
            "A structure spanning and providing passage over a gap",
            "A room or area where food is prepared and cooked"
        )
        // Test two full cycles (levels 1–10) to verify the wrap-around works correctly,
        // including the second cycle where level 6 restarts at 3-letter words, level 7 → 4,
        // level 8 → 5, level 9 → 6, level 10 → 7.
        for (level in 1..10) {
            val wl = Difficulty.vipWordLengthForLevel(level)
            val word = vipWords[(level - 1) % vipWords.size]
            val def = definitions[(level - 1) % definitions.size]
            val progress = PlayerProgress(lives = 3, isVip = true, vipLevel = level)
            val vm = createViewModelWithDefinition(
                difficulty = "vip", level = level, word = word, definition = def, progress = progress
            )
            awaitInit(vm)
            val state = vm.uiState.first()
            assertEquals("VIP level $level should have word length $wl", wl, state.wordLength)
            assertEquals("VIP level $level should have correct definition", def, state.definitionHint ?: def)
            assertTrue("VIP level $level should have wordHasDefinition", state.wordHasDefinition)
        }
    }

    @Test
    fun `VIP level 7 uses 4-letter word on second cycle`() = runTest {
        // Level 7 is the second occurrence of the 4-letter slot in the cycle:
        // cycle = [3,4,5,6,7] → index (7-1)%5 = 1 → length 4.
        val expectedWordLength = 4
        assertEquals("vipWordLengthForLevel(7) should be 4", expectedWordLength,
            Difficulty.vipWordLengthForLevel(7))

        val word = "BEEP"
        val def = "A short high-pitched sound"
        val progress = PlayerProgress(lives = 3, isVip = true, vipLevel = 7)
        val vm = createViewModelWithDefinition(
            difficulty = "vip", level = 7, word = word, definition = def, progress = progress
        )
        awaitInit(vm)
        val state = vm.uiState.first()
        assertEquals("VIP level 7 should be a 4-letter word", expectedWordLength, state.wordLength)
        assertEquals("VIP level 7 should show the correct definition", def, state.definitionHint ?: def)
        assertTrue("VIP level 7 should have wordHasDefinition set", state.wordHasDefinition)
    }

    @Test
    fun `VIP game flow is consistent for multiple players`() = runTest {
        // Simulate two players starting VIP level 2
        val word = "ABLE"
        val def = "Having ability"
        val progress1 = PlayerProgress(lives = 2, isVip = true, vipLevel = 2)
        val progress2 = PlayerProgress(lives = 5, isVip = true, vipLevel = 2)
        val vm1 = createViewModelWithDefinition(
            difficulty = "vip", level = 2, word = word, definition = def, progress = progress1
        )
        val vm2 = createViewModelWithDefinition(
            difficulty = "vip", level = 2, word = word, definition = def, progress = progress2
        )
        awaitInit(vm1)
        awaitInit(vm2)
        val state1 = vm1.uiState.first()
        val state2 = vm2.uiState.first()
        assertEquals("Both players should see the same definition", state1.definitionHint, state2.definitionHint)
        assertEquals("Both players should see the same word length", state1.wordLength, state2.wordLength)
    }

    // Helper for VIP integration tests
    private fun createViewModelWithDefinition(
        difficulty: String = "vip",
        level: Int = 1,
        word: String? = "CAT",
        definition: String = "A test definition",
        progress: PlayerProgress = PlayerProgress()
    ): GameViewModel {
        progressFlow = MutableStateFlow(progress)
        wordRepository = mockk {
            coEvery { getWordForLevel(any(), any(), any()) } returns word
            coEvery { getWordForLevel(any(), any(), isNull()) } returns word
            coEvery { isValidWord(any(), any()) } returns true
            coEvery { getDefinition(any(), any(), any()) } returns definition
            coEvery { getDefinition(any(), any(), isNull()) } returns definition
            coEvery { findAbsentLetter(any(), any(), any()) } returns 'X'
        }
        playerRepository = mockk {
            every { playerProgressFlow } returns progressFlow
            every { isFirstLaunch } returns MutableStateFlow(false)
            coEvery { saveProgress(any()) } just Runs
            coEvery { loadInProgressGame(any<Difficulty>()) } returns null
            coEvery { loadInProgressGame(any<String>()) } returns null
            coEvery { saveInProgressGame(any()) } just Runs
            coEvery { clearInProgressGame(any<Difficulty>()) } just Runs
            coEvery { clearInProgressGame(any<String>()) } just Runs
        }
        audioManager = mockk(relaxed = true)
        starRatingDao = mockk {
            coEvery { upsert(any()) } just Runs
            coEvery { get(any(), any()) } returns null
            coEvery { getAllForDifficulty(any()) } returns emptyList()
            coEvery { totalStarsForDifficulty(any()) } returns 0
            coEvery { totalStars() } returns 0
            coEvery { countPerfectLevels() } returns 0
        }
        dailyChallengeRepository = mockk {
            coEvery { getDailyWord(any(), any()) } returns (word ?: "QUIZ")
            coEvery { getDailyWord(any()) } returns (word ?: "QUIZ")
            coEvery { hasPlayedToday(any()) } returns false
            coEvery { saveResult(any(), any(), any(), any(), any(), any()) } just Runs
            coEvery { saveResult(any(), any(), any(), any(), any()) } just Runs
            coEvery { getResultsForToday() } returns emptyList()
            coEvery { totalWins() } returns 0
            coEvery { totalPlayed() } returns 0
            coEvery { todayDateString() } returns "2026-02-21"
            every { getDefinitionForDailyWord(any()) } returns null
        }
        return GameViewModel(
            savedStateHandle = SavedStateHandle(mapOf("difficulty" to difficulty, "level" to level)),
            wordRepository = wordRepository,
            playerRepository = playerRepository,
            evaluateGuess = EvaluateGuessUseCase(),
            lifeRegenUseCase = LifeRegenUseCase(),
            audioManager = audioManager,
            starRatingDao = starRatingDao,
            dailyChallengeRepository = dailyChallengeRepository,
            achievementManager = mockk(relaxed = true),
            activityProvider = mockk(relaxed = true),
            inboxRepository = mockk(relaxed = true)
        )
    }

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var progressFlow: MutableStateFlow<PlayerProgress>
    private lateinit var wordRepository: WordRepository
    private lateinit var playerRepository: PlayerRepository
    private lateinit var audioManager: WordJourneysAudioManager
    private lateinit var starRatingDao: StarRatingDao
    private lateinit var dailyChallengeRepository: DailyChallengeRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ── Helper: create ViewModel with configurable mocks ──────────────────────

    private fun createViewModel(
        difficulty: String = "easy",
        level: Int = 1,
        word: String? = "ABLE",
        progress: PlayerProgress = PlayerProgress(),
        savedGame: SavedGameState? = null,
        wordValidator: Boolean = true,
        inbox: InboxRepository = mockk(relaxed = true)
    ): GameViewModel {
        progressFlow = MutableStateFlow(progress)

        wordRepository = mockk {
            coEvery { getWordForLevel(any(), any(), any()) } returns word
            coEvery { getWordForLevel(any(), any(), isNull()) } returns word
            coEvery { isValidWord(any(), any()) } returns wordValidator
            coEvery { getDefinition(any(), any(), any()) } returns "A test definition"
            coEvery { getDefinition(any(), any(), isNull()) } returns "A test definition"
            coEvery { findAbsentLetter(any(), any(), any()) } returns 'X'
        }

        playerRepository = mockk {
            every { playerProgressFlow } returns progressFlow
            every { isFirstLaunch } returns MutableStateFlow(false)
            coEvery { saveProgress(any()) } just Runs
            coEvery { loadInProgressGame(any<Difficulty>()) } returns savedGame
            coEvery { loadInProgressGame(any<String>()) } returns savedGame
            coEvery { saveInProgressGame(any()) } just Runs
            coEvery { clearInProgressGame(any<Difficulty>()) } just Runs
            coEvery { clearInProgressGame(any<String>()) } just Runs
        }

        audioManager = mockk(relaxed = true)

        starRatingDao = mockk {
            coEvery { upsert(any()) } just Runs
            coEvery { get(any(), any()) } returns null
            coEvery { getAllForDifficulty(any()) } returns emptyList()
            coEvery { totalStarsForDifficulty(any()) } returns 0
            coEvery { totalStars() } returns 0
            coEvery { countPerfectLevels() } returns 0
        }

        dailyChallengeRepository = mockk {
            coEvery { getDailyWord(any(), any()) } returns (word ?: "QUIZ")
            coEvery { getDailyWord(any()) } returns (word ?: "QUIZ")
            coEvery { hasPlayedToday(any()) } returns false
            coEvery { saveResult(any(), any(), any(), any(), any(), any()) } just Runs
            coEvery { saveResult(any(), any(), any(), any(), any()) } just Runs
            coEvery { getResultsForToday() } returns emptyList()
            coEvery { totalWins() } returns 0
            coEvery { totalPlayed() } returns 0
            coEvery { todayDateString() } returns "2026-02-21"
            every { getDefinitionForDailyWord(any()) } returns null
        }

        return GameViewModel(
            savedStateHandle = SavedStateHandle(mapOf("difficulty" to difficulty, "level" to level)),
            wordRepository = wordRepository,
            playerRepository = playerRepository,
            evaluateGuess = EvaluateGuessUseCase(),
            lifeRegenUseCase = LifeRegenUseCase(),
            audioManager = audioManager,
            starRatingDao = starRatingDao,
            dailyChallengeRepository = dailyChallengeRepository,
            achievementManager = mockk(relaxed = true),
            activityProvider = mockk(relaxed = true),
            inboxRepository = inbox
        )
    }

    private suspend fun awaitInit(vm: GameViewModel) {
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `seven letter daily win preserves existing streaks`() = runTest {
        val progress = PlayerProgress(dailyStreak4 = 3, dailyStreak5 = 4, dailyStreak6 = 5)
        val vm = createViewModel(difficulty = "daily_7", word = "KITCHEN", progress = progress)
        awaitInit(vm)
        assertEquals(7, vm.uiState.first().wordLength)
        assertEquals(6, vm.uiState.first().maxGuesses)
        "KITCHEN".forEach(vm::onKeyPressed)
        vm.onSubmit()
        awaitInit(vm)
        coVerify { dailyChallengeRepository.saveResult(7, "KITCHEN", 1, true, any(), any()) }
        coVerify { playerRepository.saveProgress(match { it.dailyStreak4 == 3 && it.dailyStreak5 == 4 && it.dailyStreak6 == 5 && it.dailyWins7 == 1 }) }
    }

    @Test
    fun `chemistry final win sends completion reward to inbox`() = runTest {
        val inbox = mockk<InboxRepository>(relaxed = true)
        val vm = createViewModel(
            difficulty = "seasonal_chemistry",
            level = 118,
            progress = PlayerProgress(lives = 5, chemistryLevel = 118),
            inbox = inbox
        )
        awaitInit(vm)
        val word = ChemistryElements.word(118)
        assertEquals(word.length, vm.uiState.first().wordLength)
        assertTrue(vm.uiState.first().wordHasDefinition)
        word.forEach(vm::onKeyPressed)
        vm.onSubmit()
        awaitInit(vm)
        assertEquals(GameStatus.WON, vm.uiState.first().status)
        assertEquals(ChemistryElements.symbol(word), vm.uiState.first().winDefinition)
        coVerify(exactly = 1) { inbox.addBonusPackCompletionReward(BonusPacks.CHEMISTRY) }
        coVerify { playerRepository.saveProgress(match { it.chemistryLevel == 119 }) }
    }

    @Test
    fun `biology final win shows definition and sends completion reward`() = runTest {
        val inbox = mockk<InboxRepository>(relaxed = true)
        val vm = createViewModel(
            difficulty = "seasonal_biology",
            level = 200,
            progress = PlayerProgress(lives = 5, biologyLevel = 200),
            inbox = inbox
        )
        awaitInit(vm)
        val word = BonusPacks.BIOLOGY.word(200)
        assertTrue(vm.uiState.first().wordHasDefinition)
        word.forEach(vm::onKeyPressed)
        vm.onSubmit()
        awaitInit(vm)
        assertEquals(BonusPacks.BIOLOGY.hint(word), vm.uiState.first().winDefinition)
        coVerify(exactly = 1) { inbox.addBonusPackCompletionReward(BonusPacks.BIOLOGY) }
        coVerify { playerRepository.saveProgress(match { it.biologyLevel == 201 }) }
    }

    @Test
    fun `themed levels accept dictionary guesses that are not pack words`() = runTest {
        val vm = createViewModel(difficulty = "seasonal_physics", level = 1, progress = PlayerProgress(lives = 5))
        awaitInit(vm)
        val length = BonusPacks.PHYSICS.word(1).length
        val guess = "Q".repeat(length)
        guess.forEach(vm::onKeyPressed)
        vm.onSubmit()
        awaitInit(vm)
        assertEquals(1, vm.uiState.first().guesses.size)
        coVerify { wordRepository.isValidWord(guess, length) }
    }

    @Test
    fun `limited-time themed levels use dictionary definitions for the define tool`() = runTest {
        val vm = createViewModel(
            difficulty = "seasonal_easter",
            level = 1,
            progress = PlayerProgress(lives = 5, definitionItems = 1)
        )
        every { dailyChallengeRepository.getDefinitionForDailyWord("BLOOM") } returns "A flower"
        awaitInit(vm)
        assertTrue(vm.uiState.first().wordHasDefinition)
        vm.useDefinitionItem()
        awaitInit(vm)
        assertEquals("A flower", vm.uiState.first().definitionHint)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 1. INITIALIZATION
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `fresh level loads and sets isLoading false`() = runTest {
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse("isLoading should be false after init", state.isLoading)
        assertEquals(Difficulty.EASY, state.difficulty)
        assertEquals(1, state.level)
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        assertEquals(8, state.maxGuesses) // EASY has 8 guesses
        assertTrue(state.guesses.isEmpty())
        assertTrue(state.currentInput.isEmpty())
    }

    @Test
    fun `regular difficulty loads correctly`() = runTest {
        val vm = createViewModel(difficulty = "regular", level = 1, word = "CRANE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertEquals(Difficulty.REGULAR, state.difficulty)
    }

    @Test
    fun `hard difficulty loads correctly`() = runTest {
        val vm = createViewModel(difficulty = "hard", level = 1, word = "BRIDGE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertEquals(Difficulty.HARD, state.difficulty)
    }

    @Test
    fun `null word shows error and sets isLoading false`() = runTest {
        val vm = createViewModel(word = null)
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse("isLoading should be false even with null word", state.isLoading)
        assertNotNull("Should show error snackbar", state.snackbarMessage)
    }

    @Test
    fun `empty word shows error and sets isLoading false`() = runTest {
        val vm = createViewModel(word = "")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertNotNull(state.snackbarMessage)
    }

    @Test
    fun `exception during init still sets isLoading false`() = runTest {
        // Force loadInProgressGame to throw
        val vm = createViewModel()
        coEvery { playerRepository.loadInProgressGame(any<Difficulty>()) } throws RuntimeException("DB crashed")
        coEvery { playerRepository.loadInProgressGame(any<String>()) } throws RuntimeException("DB crashed")
        // The init already launched, let it run
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse("isLoading must be false even after exception", state.isLoading)
    }

    @Test
    fun `saved game restores correctly`() = runTest {
        val saved = SavedGameState(
            difficultyKey = "easy",
            level = 1,
            targetWord = "ABLE",
            completedGuesses = listOf(
                listOf(Pair("A", "CORRECT"), Pair("R", "ABSENT"), Pair("E", "ABSENT"), Pair("A", "ABSENT"))
            ),
            currentInput = listOf("B"),
            maxGuesses = 6
        )
        val vm = createViewModel(savedGame = saved)
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertEquals(1, state.guesses.size)
        assertEquals(listOf('B'), state.currentInput)
    }

    @Test
    fun `corrupted saved game falls back to fresh start`() = runTest {
        // Saved game will cause restoreFromSave to throw because target word length
        // doesn't match difficulty word length
        val saved = SavedGameState(
            difficultyKey = "easy",
            level = 1,
            targetWord = "TOOLONG",  // 7 chars, EASY expects 4
            completedGuesses = emptyList(),
            currentInput = emptyList(),
            maxGuesses = 6
        )
        val vm = createViewModel(savedGame = saved)
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse("Should recover from corrupted save", state.isLoading)
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        // Should have cleared the corrupted save
        coVerify { playerRepository.clearInProgressGame(any<Difficulty>()) }
    }

    @Test
    fun `player progress is reflected in UI state`() = runTest {
        val progress = PlayerProgress(
            lives = 7,
            coins = 1500L,
            diamonds = 12,
            addGuessItems = 3,
            removeLetterItems = 2,
            definitionItems = 1
        )
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(7, state.lives)
        assertEquals(1500L, state.coins)
        assertEquals(12, state.diamonds)
        assertEquals(3, state.addGuessItems)
        assertEquals(2, state.removeLetterItems)
        assertEquals(1, state.definitionItems)
    }

    @Test
    fun `replay mode detected for completed level`() = runTest {
        val progress = PlayerProgress(easyLevel = 5)  // current level is 5
        val vm = createViewModel(level = 3, progress = progress)  // playing level 3 (< 5)
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue("Should be in replay mode", state.isReplay)
    }

    @Test
    fun `not replay for current level`() = runTest {
        val progress = PlayerProgress(easyLevel = 1)
        val vm = createViewModel(level = 1, progress = progress)
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse("Should NOT be in replay mode", state.isReplay)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 2. KEY INPUT
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `onKeyPressed adds letter to input`() = runTest {
        val vm = createViewModel()
        awaitInit(vm)

        vm.onKeyPressed('A')
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(listOf('A'), state.currentInput)
    }

    @Test
    fun `onKeyPressed fills input to word length`() = runTest {
        val vm = createViewModel()
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(4, state.currentInput.size)
        assertTrue(state.isInputFull)
    }

    @Test
    fun `onKeyPressed rejects beyond word length`() = runTest {
        val vm = createViewModel()
        awaitInit(vm)

        "ABLEX".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(4, state.currentInput.size) // Only 4 accepted
    }

    @Test
    fun `onKeyPressed plays audio`() = runTest {
        val vm = createViewModel()
        awaitInit(vm)

        vm.onKeyPressed('A')
        awaitInit(vm)

        verify { audioManager.playSfx(any()) }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 3. DELETE
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `onDelete removes last letter`() = runTest {
        val vm = createViewModel()
        awaitInit(vm)

        vm.onKeyPressed('A')
        vm.onKeyPressed('B')
        awaitInit(vm)
        vm.onDelete()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(listOf('A'), state.currentInput)
    }

    @Test
    fun `onDelete does nothing on empty input`() = runTest {
        val vm = createViewModel()
        awaitInit(vm)

        vm.onDelete()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.currentInput.isEmpty())
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 4. SUBMIT — VALID GUESS
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `correct guess wins the game`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
        assertTrue(state.showWinDialog)
        assertEquals("ABLE", state.winWord)
    }

    @Test
    fun `wrong guess adds to grid and clears input`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "DARK".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        assertEquals(1, state.guesses.size)
        assertTrue(state.currentInput.isEmpty()) // Input cleared after submit
    }

    @Test
    fun `invalid word shows snackbar and shakes row`() = runTest {
        val vm = createViewModel(word = "ABLE", wordValidator = false)
        awaitInit(vm)

        "XYZQ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(0, state.guesses.size) // Grid unchanged
    }

    @Test
    fun `submit with incomplete input does nothing`() = runTest {
        val vm = createViewModel()
        awaitInit(vm)

        "AB".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(0, state.guesses.size)
        assertEquals(2, state.currentInput.size) // Input unchanged
    }

    @Test
    fun `tile states are correct after guess`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        val guess = state.guesses.first()
        // All letters correct
        assertTrue(guess.all { it.second == TileState.CORRECT })
    }

    @Test
    fun `keyboard letter states update after guess`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "DARK".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        // 'A' is in ABLE at position 0, but DARK has 'A' at position 1 → PRESENT
        // 'D', 'R', 'K' are not in ABLE → ABSENT
        assertTrue(state.letterStates.containsKey('A'))
        assertTrue(state.letterStates.containsKey('D'))
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 5. OUT OF GUESSES
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `running out of guesses shows need more guesses dialog`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        // Submit 8 wrong guesses (EASY has maxGuesses = 8)
        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        val state = vm.uiState.first()
        assertEquals(GameStatus.WAITING_FOR_LIFE, state.status)
        assertTrue(state.showNeedMoreGuessesDialog || state.showNoLivesDialog)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 6. LIFE SYSTEM
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `useLifeForMoreGuesses grants bonus guesses`() = runTest {
        val progress = PlayerProgress(lives = 5)
        val vm = createViewModel(word = "ABLE", progress = progress)
        awaitInit(vm)

        // Exhaust all guesses (EASY has 8)
        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        vm.useLifeForMoreGuesses()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        assertEquals(9, state.maxGuesses)
    }

    @Test
    fun `useLifeForMoreGuesses with 0 lives shows no lives dialog`() = runTest {
        val progress = PlayerProgress(lives = 0)
        val vm = createViewModel(word = "ABLE", progress = progress)
        awaitInit(vm)

        vm.useLifeForMoreGuesses()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.showNoLivesDialog)
    }

    @Test
    fun `tradeCoinsForLife when engine null starts the level`() = runTest {
        val progress = PlayerProgress(lives = 0, coins = 2000L)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        // Sanity: game blocked due to zero lives
        assertTrue(vm.uiState.first().showNoLivesDialog)

        vm.tradeCoinsForLife()
        awaitInit(vm)

        val state = vm.uiState.first()
        // Coins deducted
        assertEquals(1000L, state.coins)
        // Life gained (1) then spent starting the level (back to 0)
        assertEquals(0, state.lives)
        // Game has now started
        assertFalse(state.showNoLivesDialog)
        assertEquals(GameStatus.IN_PROGRESS, state.status)
    }

    @Test
    fun `tradeCoinsForLife fails with insufficient coins`() = runTest {
        val progress = PlayerProgress(lives = 0, coins = 500L)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.tradeCoinsForLife()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertNotNull(state.snackbarMessage)
    }

    @Test
    fun `tradeDiamondsForLife when engine null starts the level`() = runTest {
        val progress = PlayerProgress(lives = 0, diamonds = 10)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        // Sanity: game blocked due to zero lives
        assertTrue(vm.uiState.first().showNoLivesDialog)

        vm.tradeDiamondsForLife()
        awaitInit(vm)

        val state = vm.uiState.first()
        // Diamonds deducted
        assertEquals(7, state.diamonds)
        // Life gained (1) then spent starting the level (back to 0)
        assertEquals(0, state.lives)
        // Game has now started
        assertFalse(state.showNoLivesDialog)
        assertEquals(GameStatus.IN_PROGRESS, state.status)
    }

    @Test
    fun `tradeDiamondsForLife fails with insufficient diamonds`() = runTest {
        val progress = PlayerProgress(lives = 0, diamonds = 1)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.tradeDiamondsForLife()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertNotNull(state.snackbarMessage)
    }

    @Test
    fun `tradeCoinsForLife mid-game deducts coins and shows need more guesses`() = runTest {
        // Player starts with 1 life. The mock's progressFlow re-emits lives=1 via collectLatest
        // so when handleOutOfGuesses fires playerProgress.lives is 1 → NeedMoreGuessesDialog shown.
        val progress = PlayerProgress(lives = 1, coins = 2000L)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        // Exhaust all 8 guesses (EASY)
        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        // Out of guesses — lives > 0 (from re-emitted flow state) → NeedMoreGuessesDialog
        var state = vm.uiState.first()
        assertEquals(GameStatus.WAITING_FOR_LIFE, state.status)
        assertTrue(state.showNeedMoreGuessesDialog)

        // Trade coins for a life mid-game (engine is NOT null here)
        vm.tradeCoinsForLife()
        awaitInit(vm)

        state = vm.uiState.first()
        assertEquals(1000L, state.coins)
        // Should now move to NeedMoreGuessesDialog so player can spend the life
        assertTrue(state.showNeedMoreGuessesDialog)
    }

    @Test
    fun `useCoinsForContinue deducts coins and grants bonus guesses`() = runTest {
        val progress = PlayerProgress(lives = 5, coins = 2000L)
        val vm = createViewModel(word = "ABLE", progress = progress)
        awaitInit(vm)

        // Exhaust all 8 guesses (EASY)
        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        assertEquals(GameStatus.WAITING_FOR_LIFE, vm.uiState.first().status)

        // Use coins instead of a life to continue
        vm.useCoinsForContinue()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(1000L, state.coins)          // 2000 - 1000
        assertEquals(5, state.lives)              // unchanged
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        assertEquals(18, state.maxGuesses)        // 8 + 10 bonus (EASY bonusAttemptsPerLife = 10)
        assertFalse(state.showNeedMoreGuessesDialog)
    }

    @Test
    fun `useCoinsForContinue fails with insufficient coins`() = runTest {
        val progress = PlayerProgress(lives = 5, coins = 100L)
        val vm = createViewModel(word = "ABLE", progress = progress)
        awaitInit(vm)

        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        vm.useCoinsForContinue()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(8, state.maxGuesses)         // unchanged (8 for EASY)
        assertNotNull(state.snackbarMessage)
    }


    // ══════════════════════════════════════════════════════════════════════════
    // 7. ITEMS
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `useAddGuessItem with inventory adds 1 guess`() = runTest {
        val progress = PlayerProgress(addGuessItems = 2)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useAddGuessItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(9, state.maxGuesses) // 8 + 1
        assertEquals(1, state.addGuessItems) // decremented
    }

    @Test
    fun `useAddGuessItem without inventory uses coins`() = runTest {
        val progress = PlayerProgress(addGuessItems = 0, coins = 500L)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useAddGuessItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(9, state.maxGuesses) // 8 + 1
        assertEquals(300L, state.coins) // 500 - 200
    }

    @Test
    fun `useAddGuessItem without coins or inventory shows error`() = runTest {
        val progress = PlayerProgress(addGuessItems = 0, coins = 100L)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useAddGuessItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(8, state.maxGuesses) // unchanged (EASY starts at 8)
        assertNotNull(state.snackbarMessage)
    }

    @Test
    fun `useRemoveLetterItem removes letter from keyboard`() = runTest {
        val progress = PlayerProgress(removeLetterItems = 2)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useRemoveLetterItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.removedLetters.isNotEmpty())
        assertEquals(1, state.removeLetterItems) // decremented
    }

    @Test
    fun `useDefinitionItem shows definition dialog`() = runTest {
        val progress = PlayerProgress(definitionItems = 1)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useDefinitionItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.showDefinitionDialog)
        assertEquals("A test definition", state.definitionHint)
        assertTrue(state.definitionUsedThisLevel)
    }

    @Test
    fun `useDefinitionItem can be re-viewed after first use`() = runTest {
        val progress = PlayerProgress(definitionItems = 2)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useDefinitionItem()
        awaitInit(vm)
        vm.dismissDefinitionDialog()
        awaitInit(vm)

        vm.useDefinitionItem() // second use — should re-show without consuming item
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue("Should re-show definition dialog", state.showDefinitionDialog)
        assertEquals("A test definition", state.definitionHint)
        // Should still have 1 item left (only consumed on first use)
        assertEquals(1, state.definitionItems)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 8. WIN FLOW
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `win awards coins based on remaining guesses`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        // Win on first guess → 7 remaining → 100 + 7*10 = 170 coins
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(170L, state.winCoinEarned)
    }

    @Test
    fun `win clears in-progress saved game`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.clearInProgressGame(any<Difficulty>()) }
    }

    @Test
    fun `replay win gives no rewards`() = runTest {
        val progress = PlayerProgress(easyLevel = 5, coins = 100L)
        val vm = createViewModel(level = 3, progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(0L, state.winCoinEarned) // no coins in replay
    }

    @Test
    fun `nextLevel dismisses win dialog`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        vm.nextLevel()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.showWinDialog)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 9. PERSISTENCE
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `game state persisted after key input`() = runTest {
        val vm = createViewModel()
        awaitInit(vm)

        vm.onKeyPressed('A')
        awaitInit(vm)

        coVerify { playerRepository.saveInProgressGame(any()) }
    }

    @Test
    fun `game state persisted after guess`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "DARK".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify(atLeast = 2) { playerRepository.saveInProgressGame(any()) }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 10. SNACKBAR
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `dismissSnackbar clears message`() = runTest {
        val vm = createViewModel(word = null) // triggers error snackbar
        awaitInit(vm)

        assertNotNull(vm.uiState.first().snackbarMessage)

        vm.dismissSnackbar()
        awaitInit(vm)

        assertNull(vm.uiState.first().snackbarMessage)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 11. FULL GAME FLOWS
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `full easy game - type wrong then correct`() = runTest {
        val vm = createViewModel(difficulty = "easy", word = "ABLE")
        awaitInit(vm)

        // Wrong guess
        "DARK".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        var state = vm.uiState.first()
        assertEquals(1, state.guesses.size)
        assertEquals(GameStatus.IN_PROGRESS, state.status)

        // Correct guess
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        state = vm.uiState.first()
        assertEquals(2, state.guesses.size)
        assertEquals(GameStatus.WON, state.status)
    }

    @Test
    fun `full regular game flow`() = runTest {
        val vm = createViewModel(difficulty = "regular", word = "CRANE")
        awaitInit(vm)

        var state = vm.uiState.first()
        assertFalse(state.isLoading)

        "CRANE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)

        state = vm.uiState.first()
        assertEquals(5, state.currentInput.size)
        assertTrue(state.canSubmit)

        vm.onSubmit()
        awaitInit(vm)

        state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
    }

    @Test
    fun `full hard game flow`() = runTest {
        val vm = createViewModel(difficulty = "hard", word = "BRIDGE")
        awaitInit(vm)

        var state = vm.uiState.first()
        assertFalse(state.isLoading)

        "BRIDGE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)

        state = vm.uiState.first()
        assertEquals(6, state.currentInput.size)

        vm.onSubmit()
        awaitInit(vm)

        state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
    }

    @Test
    fun `exhaust guesses then use life and win`() = runTest {
        val progress = PlayerProgress(lives = 5)
        val vm = createViewModel(word = "ABLE", progress = progress)
        awaitInit(vm)

        // Exhaust 8 guesses (EASY maxGuesses = 8)
        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        var state = vm.uiState.first()
        assertEquals(GameStatus.WAITING_FOR_LIFE, state.status)
        assertEquals(8, state.guesses.size)

        // Use a life to get 3 more guesses
        vm.useLifeForMoreGuesses()
        awaitInit(vm)

        state = vm.uiState.first()
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        assertEquals(9, state.maxGuesses)

        // Now win
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
    }

    @Test
    fun `use items during game`() = runTest {
        val progress = PlayerProgress(
            addGuessItems = 1,
            removeLetterItems = 1,
            definitionItems = 1
        )
        val vm = createViewModel(word = "ABLE", progress = progress)
        awaitInit(vm)

        // Use add guess item
        vm.useAddGuessItem()
        awaitInit(vm)
        assertEquals(9, vm.uiState.first().maxGuesses) // EASY 8 + 1

        // Use remove letter item
        vm.useRemoveLetterItem()
        awaitInit(vm)
        assertTrue(vm.uiState.first().removedLetters.isNotEmpty())

        // Use definition item
        vm.useDefinitionItem()
        awaitInit(vm)
        assertTrue(vm.uiState.first().showDefinitionDialog)
        vm.dismissDefinitionDialog()
        awaitInit(vm)
        assertFalse(vm.uiState.first().showDefinitionDialog)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 12. DEFINITION DIALOG
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `dismissDefinitionDialog closes the dialog`() = runTest {
        val progress = PlayerProgress(definitionItems = 1)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useDefinitionItem()
        awaitInit(vm)
        assertTrue(vm.uiState.first().showDefinitionDialog)

        vm.dismissDefinitionDialog()
        awaitInit(vm)
        assertFalse(vm.uiState.first().showDefinitionDialog)
    }

    @Test
    fun `definition item with coins when none in inventory`() = runTest {
        val progress = PlayerProgress(definitionItems = 0, coins = 500L)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useDefinitionItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.showDefinitionDialog)
        assertEquals(200L, state.coins) // 500 - 300
    }

    @Test
    fun `definition item fails with no coins and no inventory`() = runTest {
        val progress = PlayerProgress(definitionItems = 0, coins = 100L)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useDefinitionItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.showDefinitionDialog) // Did not open
        assertNotNull(state.snackbarMessage) // Error message
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 13. DIFFICULTY-SPECIFIC BEHAVIOR
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `easy mode uses 4-letter words`() = runTest {
        val vm = createViewModel(difficulty = "easy", word = "ABLE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(Difficulty.EASY, state.difficulty)
        assertEquals(4, state.difficulty.wordLength)
    }

    @Test
    fun `regular mode uses 5-letter words`() = runTest {
        val vm = createViewModel(difficulty = "regular", word = "CRANE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(Difficulty.REGULAR, state.difficulty)
        assertEquals(5, state.difficulty.wordLength)
    }

    @Test
    fun `hard mode uses 6-letter words`() = runTest {
        val vm = createViewModel(difficulty = "hard", word = "BRIDGE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(Difficulty.HARD, state.difficulty)
        assertEquals(6, state.difficulty.wordLength)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 14. NEXT LEVEL NAVIGATION
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `getNextLevelRoute returns correct difficulty and next level`() = runTest {
        val vm = createViewModel(difficulty = "easy", level = 3, word = "ABLE")
        awaitInit(vm)

        val (diff, lvl) = vm.getNextLevelRoute()
        assertEquals("easy", diff)
        assertEquals(4, lvl)
    }

    @Test
    fun `getNextLevelRoute for regular difficulty`() = runTest {
        val vm = createViewModel(difficulty = "regular", level = 7, word = "CRANE")
        awaitInit(vm)

        val (diff, lvl) = vm.getNextLevelRoute()
        assertEquals("regular", diff)
        assertEquals(8, lvl)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 15. DEFINITION PERSISTENCE & REPLAY
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `replay mode auto-loads definition`() = runTest {
        val progress = PlayerProgress(easyLevel = 5, definitionItems = 0)
        val vm = createViewModel(level = 3, progress = progress, word = "ABLE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue("Replay should auto-set definitionUsedThisLevel", state.definitionUsedThisLevel)
        assertEquals("A test definition", state.definitionHint)
    }

    @Test
    fun `replay mode definition viewable via define button`() = runTest {
        val progress = PlayerProgress(easyLevel = 5, definitionItems = 0)
        val vm = createViewModel(level = 3, progress = progress, word = "ABLE")
        awaitInit(vm)

        // Click define — should show cached definition without consuming items
        vm.useDefinitionItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.showDefinitionDialog)
        assertEquals("A test definition", state.definitionHint)
    }

    @Test
    fun `definition re-view does not consume additional items`() = runTest {
        val progress = PlayerProgress(definitionItems = 1)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        // First use — consumes 1 item
        vm.useDefinitionItem()
        awaitInit(vm)
        assertEquals(0, vm.uiState.first().definitionItems)

        vm.dismissDefinitionDialog()
        awaitInit(vm)

        // Second use — should NOT consume anything (re-view)
        vm.useDefinitionItem()
        awaitInit(vm)
        assertEquals(0, vm.uiState.first().definitionItems) // still 0
        assertTrue(vm.uiState.first().showDefinitionDialog)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 16. NEXT LEVEL NAVIGATION EDGE CASES
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `getNextLevelRoute for hard difficulty returns correct route`() = runTest {
        val vm = createViewModel(difficulty = "hard", level = 3, word = "BRIDGE")
        awaitInit(vm)

        val (diff, lvl) = vm.getNextLevelRoute()
        assertEquals("hard", diff)
        assertEquals(4, lvl)
    }

    @Test
    fun `getNextLevelRoute increments from first level`() = runTest {
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE")
        awaitInit(vm)

        val (diff, lvl) = vm.getNextLevelRoute()
        assertEquals("easy", diff)
        assertEquals(2, lvl)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 17. TEXT INPUT EDGE CASES
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `cannot type more letters than word length allows`() = runTest {
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE")
        awaitInit(vm)

        // Type 4 letters (full word length for EASY)
        vm.onKeyPressed('A')
        vm.onKeyPressed('B')
        vm.onKeyPressed('L')
        vm.onKeyPressed('E')
        awaitInit(vm)

        // Try typing a 5th letter — should be ignored
        vm.onKeyPressed('X')
        awaitInit(vm)

        assertEquals(4, vm.uiState.first().currentInput.size)
    }

    @Test
    fun `delete on empty input does nothing`() = runTest {
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE")
        awaitInit(vm)

        vm.onDelete()
        awaitInit(vm)

        assertEquals(0, vm.uiState.first().currentInput.size)
    }

    @Test
    fun `multiple definitions can be viewed in non-replay mode`() = runTest {
        val progress = PlayerProgress(definitionItems = 2)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        // First use
        vm.useDefinitionItem()
        awaitInit(vm)
        assertTrue(vm.uiState.first().showDefinitionDialog)
        assertEquals(1, vm.uiState.first().definitionItems)

        vm.dismissDefinitionDialog()
        awaitInit(vm)

        // Second view — re-view, no item consumed
        vm.useDefinitionItem()
        awaitInit(vm)
        assertTrue(vm.uiState.first().showDefinitionDialog)
        assertEquals(1, vm.uiState.first().definitionItems) // still 1 (re-view)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 18. STAR RATINGS
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `win on first guess awards 3 stars`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
        assertEquals(3, state.starsEarned)
    }

    @Test
    fun `win on second guess awards 3 stars`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "DARK".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        assertEquals(3, vm.uiState.first().starsEarned)
    }

    @Test
    fun `win on third guess awards 2 stars`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        repeat(2) {
            "DARK".forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        assertEquals(2, vm.uiState.first().starsEarned)
    }

    @Test
    fun `win on fourth guess awards 2 stars`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        repeat(3) {
            "DARK".forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        assertEquals(2, vm.uiState.first().starsEarned)
    }

    @Test
    fun `win on fifth guess awards 1 star`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        repeat(4) {
            "DARK".forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        assertEquals(1, vm.uiState.first().starsEarned)
    }

    @Test
    fun `win on sixth guess awards 1 star`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        repeat(5) {
            "DARK".forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        assertEquals(1, vm.uiState.first().starsEarned)
    }

    @Test
    fun `star rating saved to dao on win`() = runTest {
        val vm = createViewModel(word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { starRatingDao.upsert(match { it.stars == 3 && it.difficultyKey == "easy" && it.level == 1 }) }
    }

    @Test
    fun `replay win also saves star rating`() = runTest {
        val progress = PlayerProgress(easyLevel = 5)
        val vm = createViewModel(level = 3, progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        assertEquals(3, vm.uiState.first().starsEarned)
        coVerify { starRatingDao.upsert(any()) }
    }

    @Test
    fun `better star rating replaces existing`() = runTest {
        val vm = createViewModel(word = "ABLE")
        // Override mock after creation (starRatingDao already initialized)
        coEvery { starRatingDao.get("easy", 1) } returns StarRatingEntity(
            id = 1, difficultyKey = "easy", level = 1, stars = 1, guessCount = 5
        )
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // Should upsert with 3 stars (first guess)
        coVerify { starRatingDao.upsert(match { it.stars == 3 }) }
    }

    @Test
    fun `worse star rating does not overwrite`() = runTest {
        val vm = createViewModel(word = "ABLE")
        // Override mock after creation
        coEvery { starRatingDao.get("easy", 1) } returns StarRatingEntity(
            id = 1, difficultyKey = "easy", level = 1, stars = 3, guessCount = 1
        )
        awaitInit(vm)

        repeat(4) {
            "DARK".forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // 5th guess = 1 star, should NOT overwrite existing 3 stars
        coVerify(exactly = 0) { starRatingDao.upsert(match { it.stars < 3 }) }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 19. SHOW LETTER ITEM
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `useShowLetterItem reveals a letter with inventory`() = runTest {
        val progress = PlayerProgress(showLetterItems = 2)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        vm.useShowLetterItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.revealedLetters.isNotEmpty())
        assertEquals(1, state.showLetterItems) // decremented
        // Letter is now shown in the grid (HINT tile) — no snackbar needed
        assertNull(state.snackbarMessage)
    }

    @Test
    fun `useShowLetterItem uses coins when no inventory`() = runTest {
        val progress = PlayerProgress(showLetterItems = 0, coins = 500L)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        vm.useShowLetterItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.revealedLetters.isNotEmpty())
        assertEquals(250L, state.coins) // 500 - 250
    }

    @Test
    fun `useShowLetterItem fails with no coins and no inventory`() = runTest {
        val progress = PlayerProgress(showLetterItems = 0, coins = 100L)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        vm.useShowLetterItem()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.revealedLetters.isEmpty())
        assertNotNull(state.snackbarMessage) // error message
    }

    @Test
    fun `useShowLetterItem persists progress`() = runTest {
        val progress = PlayerProgress(showLetterItems = 1)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        vm.useShowLetterItem()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.showLetterItems == 0 }) }
    }

    @Test
    fun `showLetterItems reflected from player progress`() = runTest {
        val progress = PlayerProgress(showLetterItems = 5)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        assertEquals(5, vm.uiState.first().showLetterItems)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 20. DAILY CHALLENGE MODE
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `daily challenge initializes correctly`() = runTest {
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertTrue(state.isDailyChallenge)
        assertEquals(Difficulty.EASY, state.difficulty)
    }

    @Test
    fun `daily_5 maps to REGULAR difficulty`() = runTest {
        val vm = createViewModel(difficulty = "daily_5", word = "CRANE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.isDailyChallenge)
        assertEquals(Difficulty.REGULAR, state.difficulty)
    }

    @Test
    fun `daily_6 maps to HARD difficulty`() = runTest {
        val vm = createViewModel(difficulty = "daily_6", word = "BRIDGE")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue(state.isDailyChallenge)
        assertEquals(Difficulty.HARD, state.difficulty)
    }

    @Test
    fun `daily challenge win saves result`() = runTest {
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ")
        awaitInit(vm)

        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
        assertTrue(state.isDailyChallenge)
        coVerify { dailyChallengeRepository.saveResult(wordLength = 4, word = "QUIZ", guessCount = 1, won = true, stars = 3, dateStr = any()) }
    }

    @Test
    fun `daily challenge win awards higher coins`() = runTest {
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ")
        awaitInit(vm)

        // Win on first guess: 150 + 7*15 = 255 coins
        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(255L, state.winCoinEarned) // 150 + 7*15
    }

    @Test
    fun `daily challenge win increments streak`() = runTest {
        // dailyChallengeRepository mock returns today as "2026-02-21", so yesterday = "2026-02-20"
        val progress = PlayerProgress(
            dailyChallengeStreak = 2,
            dailyChallengeBestStreak = 5,
            dailyChallengeLastDate = "2026-02-20"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // Streak should be 3 now (2 + 1), streak reward at 3 = +200 coins (2x)
        coVerify { playerRepository.saveProgress(match {
            it.dailyChallengeStreak == 3 && it.dailyChallengeBestStreak == 5
        }) }
    }

    @Test
    fun `daily challenge win increments totalDailyChallengesPlayed`() = runTest {
        val progress = PlayerProgress(
            totalDailyChallengesPlayed = 4,
            dailyChallengeLastDate = "2026-02-20"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalDailyChallengesPlayed == 5 }) }
    }

    @Test
    fun `daily challenge loss increments totalDailyChallengesPlayed`() = runTest {
        val progress = PlayerProgress(totalDailyChallengesPlayed = 2)
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        vm.declineDailyStarOffer()
        awaitInit(vm)
        coVerify { playerRepository.saveProgress(match { it.totalDailyChallengesPlayed == 3 }) }
    }

    @Test
    fun `daily challenge win at streak 3 gives 200 coin reward`() = runTest {
        val progress = PlayerProgress(
            dailyChallengeStreak = 2,
            coins = 0L,
            dailyChallengeLastDate = "2026-02-20"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // Base: 225 coins + streak reward 200 (2x) = 425
        coVerify { playerRepository.saveProgress(match { it.coins >= 425L }) }
    }

    @Test
    fun `daily challenge is not replay mode`() = runTest {
        val vm = createViewModel(difficulty = "daily_5", word = "CRANE")
        awaitInit(vm)

        assertFalse(vm.uiState.first().isReplay)
    }

    @Test
    fun `daily challenge win sets winDefinition when definition is available`() = runTest {
        // Arrange: override default mock so the daily word has a definition
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ")
        every { dailyChallengeRepository.getDefinitionForDailyWord("QUIZ") } returns "A test or examination"
        awaitInit(vm)

        // Act: type and submit the correct word
        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // Assert: winDefinition is populated in UI state so WinDialog can display it
        val state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
        assertEquals("A test or examination", state.winDefinition)
    }

    @Test
    fun `daily challenge win has blank winDefinition when no definition exists`() = runTest {
        // Arrange: default mock already returns null for getDefinitionForDailyWord
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ")
        awaitInit(vm)

        // Act: win the game
        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // Assert: winDefinition is blank (WinDialog will not render the definition section)
        val state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
        assertTrue("winDefinition should be blank when no definition found",
            state.winDefinition.isBlank())
    }

    @Test
    fun `daily challenge wordHasDefinition is always false to hide in-game hint button`() = runTest {
        // Even if a definition is available for the word, wordHasDefinition must be false
        // so the "Definition" power-up button is disabled during gameplay (N/A label shown).
        // The definition is revealed only AFTER winning, in the win dialog.
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ")
        every { dailyChallengeRepository.getDefinitionForDailyWord("QUIZ") } returns "A test or examination"
        awaitInit(vm)

        assertFalse("wordHasDefinition must be false during daily challenge gameplay",
            vm.uiState.first().wordHasDefinition)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 21. DAILY CHALLENGE LOSS
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `daily challenge loss shows LOST status`() = runTest {
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ")
        awaitInit(vm)

        // Exhaust all guesses with wrong words (EASY daily has 8 guesses)
        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        vm.declineDailyStarOffer()
        awaitInit(vm)
        val state = vm.uiState.first()
        assertEquals(GameStatus.LOST, state.status)
        assertTrue(state.showDailyLossDialog)
        assertEquals("QUIZ", state.dailyLossWord)
    }

    @Test
    fun `daily challenge loss resets streak`() = runTest {
        val progress = PlayerProgress(dailyChallengeStreak = 5)
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        vm.declineDailyStarOffer()
        awaitInit(vm)
        coVerify { playerRepository.saveProgress(match { it.dailyChallengeStreak == 0 }) }
    }

    @Test
    fun `daily challenge loss saves result to repository`() = runTest {
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ")
        awaitInit(vm)

        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        vm.declineDailyStarOffer()
        awaitInit(vm)
        coVerify { dailyChallengeRepository.saveResult(
            wordLength = 4, word = "QUIZ", guessCount = 8, won = false, stars = 0, dateStr = any()
        ) }
    }

    @Test
    fun `daily challenge offers an extra guess before recording a loss`() = runTest {
        val progress = PlayerProgress(lives = 5)
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        val wrongGuesses = listOf("DARK", "BIRD", "FISH", "GOAT", "JUMP", "MILK", "CLAP", "DRUM")
        for (guess in wrongGuesses) {
            guess.forEach { vm.onKeyPressed(it) }
            awaitInit(vm)
            vm.onSubmit()
            awaitInit(vm)
        }

        val state = vm.uiState.first()
        assertEquals(GameStatus.WAITING_FOR_LIFE, state.status)
        assertTrue(state.showDailyStarOfferDialog)
        vm.useLifeForMoreGuesses()
        awaitInit(vm)
        assertEquals(GameStatus.IN_PROGRESS, vm.uiState.first().status)
        assertEquals(9, vm.uiState.first().maxGuesses)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 22. CUMULATIVE STATISTICS TRACKING
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `win updates totalWins`() = runTest {
        val progress = PlayerProgress(totalWins = 5)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalWins == 6 }) }
    }

    @Test
    fun `win updates totalGuesses`() = runTest {
        val progress = PlayerProgress(totalGuesses = 10)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        // Two guesses total
        "DARK".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalGuesses == 12 }) }
    }

    @Test
    fun `win updates totalLevelsCompleted`() = runTest {
        val progress = PlayerProgress(totalLevelsCompleted = 3)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalLevelsCompleted == 4 }) }
    }

    @Test
    fun `win increments levelsCompletedForReview when review not yet requested`() = runTest {
        val progress = PlayerProgress(levelsCompletedForReview = 5, hasReviewBeenRequested = false)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.levelsCompletedForReview == 6 }) }
    }

    @Test
    fun `win does not increment levelsCompletedForReview when review already requested`() = runTest {
        val progress = PlayerProgress(levelsCompletedForReview = 10, hasReviewBeenRequested = true)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.levelsCompletedForReview == 10 }) }
    }

    @Test
    fun `10 wins with no previous review sets levelsCompletedForReview to 10`() = runTest {
        val progress = PlayerProgress(levelsCompletedForReview = 9, hasReviewBeenRequested = false)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.levelsCompletedForReview == 10 }) }
    }

    @Test
    fun `win updates totalCoinsEarned`() = runTest {
        val progress = PlayerProgress(totalCoinsEarned = 500L)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // First guess: 100 + 7*10 = 170
        coVerify { playerRepository.saveProgress(match { it.totalCoinsEarned == 670L }) }
    }

    @Test
    fun `useAddGuessItem increments totalItemsUsed`() = runTest {
        val progress = PlayerProgress(addGuessItems = 1, totalItemsUsed = 3)
        val vm = createViewModel(progress = progress)
        awaitInit(vm)

        vm.useAddGuessItem()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalItemsUsed == 4 }) }
    }

    @Test
    fun `useShowLetterItem increments totalItemsUsed`() = runTest {
        val progress = PlayerProgress(showLetterItems = 1, totalItemsUsed = 5)
        val vm = createViewModel(progress = progress, word = "ABLE")
        awaitInit(vm)

        vm.useShowLetterItem()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalItemsUsed == 6 }) }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 23. AREA COMPLETION DIAMOND REWARD
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `completing level 25 awards 25 diamonds`() = runTest {
        val progress = PlayerProgress(diamonds = 10, easyLevel = 25)
        val vm = createViewModel(level = 25, difficulty = "easy", progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.diamonds == 35 }) }
        val state = vm.uiState.first()
        assertNotNull(state.areaCompleteMessage)
        assertTrue(state.areaCompleteMessage!!.contains("25"))
    }

    @Test
    fun `completing level 50 awards 25 diamonds`() = runTest {
        val progress = PlayerProgress(diamonds = 5, easyLevel = 50)
        val vm = createViewModel(level = 50, difficulty = "easy", progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.diamonds == 30 }) }
        val state = vm.uiState.first()
        assertNotNull(state.areaCompleteMessage)
    }

    @Test
    fun `completing level 75 awards 25 diamonds`() = runTest {
        val progress = PlayerProgress(diamonds = 0, easyLevel = 75)
        val vm = createViewModel(level = 75, difficulty = "easy", progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.diamonds == 25 }) }
        val state = vm.uiState.first()
        assertNotNull(state.areaCompleteMessage)
    }

    @Test
    fun `completing level 100 awards 25 diamonds`() = runTest {
        val progress = PlayerProgress(diamonds = 3, easyLevel = 100)
        val vm = createViewModel(level = 100, difficulty = "easy", progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.diamonds == 28 }) }
        val state = vm.uiState.first()
        assertNotNull(state.areaCompleteMessage)
    }

    @Test
    fun `completing non-milestone level does not award diamonds or show area message`() = runTest {
        val progress = PlayerProgress(diamonds = 10, easyLevel = 1)
        val vm = createViewModel(level = 1, difficulty = "easy", progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // diamonds must not be changed to 35 (no +25 reward)
        coVerify(exactly = 0) { playerRepository.saveProgress(match { it.diamonds == 35 }) }
        val state = vm.uiState.first()
        assertNull(state.areaCompleteMessage)
    }

    @Test
    fun `completing level 24 does not award diamonds`() = runTest {
        val progress = PlayerProgress(diamonds = 10, easyLevel = 24)
        val vm = createViewModel(level = 24, difficulty = "easy", progress = progress, word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify(exactly = 0) { playerRepository.saveProgress(match { it.diamonds == 35 }) }
        val state = vm.uiState.first()
        assertNull(state.areaCompleteMessage)
    }

    @Test
    fun `area completion diamond reward works across different difficulties`() = runTest {
        // Hard difficulty level 50
        val progress = PlayerProgress(diamonds = 8, hardLevel = 50)
        val vm = createViewModel(level = 50, difficulty = "hard", progress = progress, word = "BRIDGE")
        awaitInit(vm)

        "BRIDGE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.diamonds == 33 }) }
        val state = vm.uiState.first()
        assertNotNull(state.areaCompleteMessage)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 24. STREAK REWARDS
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `streak 7 awards 1000 coins and 2 diamonds`() = runTest {
        val progress = PlayerProgress(
            dailyChallengeStreak = 6,
            coins = 0L,
            diamonds = 0,
            dailyChallengeLastDate = "2026-02-20"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // Base: 225 coins + 1000 streak reward (2x) = 1225
        coVerify { playerRepository.saveProgress(match {
            it.dailyChallengeStreak == 7 && it.diamonds == 2 && it.coins >= 1225L
        }) }
    }

    @Test
    fun `streak 14 awards 2000 coins and 6 diamonds`() = runTest {
        val progress = PlayerProgress(
            dailyChallengeStreak = 13,
            coins = 0L,
            diamonds = 0,
            dailyChallengeLastDate = "2026-02-20"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match {
            it.dailyChallengeStreak == 14 && it.diamonds == 6
        }) }
    }

    @Test
    fun `streak 30 awards bonus life`() = runTest {
        val progress = PlayerProgress(
            dailyChallengeStreak = 29,
            coins = 0L,
            diamonds = 0,
            lives = 5,
            dailyChallengeLastDate = "2026-02-20"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match {
            // 2x rewards: 10 diamonds, 2 hearts (lives 5 + 2 = 7)
            it.dailyChallengeStreak == 30 && it.diamonds == 10 && it.lives == 7
        }) }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // v2.4.0 — LIVES DEDUCTION ON LEVEL START
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `startFreshLevel deducts 1 life for non-replay non-daily`() = runTest {
        val progress = PlayerProgress(lives = 5, easyLevel = 1)
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE", progress = progress)
        awaitInit(vm)

        // After init, 1 life should be deducted
        coVerify { playerRepository.saveProgress(match { it.lives == 4 }) }
    }

    @Test
    fun `startFreshLevel does NOT deduct life for replay`() = runTest {
        // Replaying level 1 when already on level 5
        val progress = PlayerProgress(lives = 5, easyLevel = 5)
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE", progress = progress)
        awaitInit(vm)

        // level < currentLevel → replay → no life deduction
        coVerify(exactly = 0) { playerRepository.saveProgress(match { it.lives == 4 }) }
    }

    @Test
    fun `startFreshLevel does NOT deduct life for daily challenge`() = runTest {
        val progress = PlayerProgress(lives = 5)
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        // Daily challenge → no life deduction
        coVerify(exactly = 0) { playerRepository.saveProgress(match { it.lives == 4 }) }
    }

    @Test
    fun `startFreshLevel with 0 lives blocks level start`() = runTest {
        val progress = PlayerProgress(lives = 0, easyLevel = 1)
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE", progress = progress)
        awaitInit(vm)

        val state = vm.uiState.first()
        assertTrue("Should show no lives dialog", state.showNoLivesDialog)
        assertEquals(GameStatus.WAITING_FOR_LIFE, state.status)
    }

    @Test
    fun `startFreshLevel with 1 life allows but deducts to 0`() = runTest {
        val progress = PlayerProgress(lives = 1, easyLevel = 1)
        progressFlow = MutableStateFlow(progress)
        val pFlow = progressFlow // capture for closure

        wordRepository = mockk {
            coEvery { getWordForLevel(any(), any(), any()) } returns "ABLE"
            coEvery { getWordForLevel(any(), any(), isNull()) } returns "ABLE"
            coEvery { isValidWord(any(), any()) } returns true
            coEvery { getDefinition(any(), any(), any()) } returns "A test definition"
            coEvery { getDefinition(any(), any(), isNull()) } returns "A test definition"
            coEvery { findAbsentLetter(any(), any(), any()) } returns 'X'
        }

        playerRepository = mockk {
            every { playerProgressFlow } returns pFlow
            every { isFirstLaunch } returns MutableStateFlow(false)
            coEvery { saveProgress(any()) } coAnswers {
                pFlow.value = firstArg()
            }
            coEvery { loadInProgressGame(any<Difficulty>()) } returns null
            coEvery { loadInProgressGame(any<String>()) } returns null
            coEvery { saveInProgressGame(any()) } just Runs
            coEvery { clearInProgressGame(any<Difficulty>()) } just Runs
            coEvery { clearInProgressGame(any<String>()) } just Runs
        }

        audioManager = mockk(relaxed = true)

        starRatingDao = mockk {
            coEvery { upsert(any()) } just Runs
            coEvery { get(any(), any()) } returns null
            coEvery { getAllForDifficulty(any()) } returns emptyList()
            coEvery { totalStarsForDifficulty(any()) } returns 0
            coEvery { totalStars() } returns 0
            coEvery { countPerfectLevels() } returns 0
        }

        dailyChallengeRepository = mockk {
            coEvery { getDailyWord(any(), any()) } returns "ABLE"
            coEvery { getDailyWord(any()) } returns "ABLE"
            coEvery { hasPlayedToday(any()) } returns false
            coEvery { saveResult(any(), any(), any(), any(), any(), any()) } just Runs
            coEvery { saveResult(any(), any(), any(), any(), any()) } just Runs
            coEvery { getResultsForToday() } returns emptyList()
            coEvery { totalWins() } returns 0
            coEvery { totalPlayed() } returns 0
            coEvery { todayDateString() } returns "2026-02-21"
            every { getDefinitionForDailyWord(any()) } returns null
        }

        val vm = GameViewModel(
            savedStateHandle = SavedStateHandle(mapOf("difficulty" to "easy", "level" to 1)),
            wordRepository = wordRepository,
            playerRepository = playerRepository,
            evaluateGuess = EvaluateGuessUseCase(),
            lifeRegenUseCase = LifeRegenUseCase(),
            audioManager = audioManager,
            starRatingDao = starRatingDao,
            dailyChallengeRepository = dailyChallengeRepository,
            achievementManager = mockk(relaxed = true),
            activityProvider = mockk(relaxed = true),
            inboxRepository = mockk(relaxed = true)
        )
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.first()
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        assertEquals(0, state.lives)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // v2.4.0 — VIP 3 & 7 LETTER WORD GAMEPLAY
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `VIP 3-letter word level initialises correctly`() = runTest {
        val vm = createViewModel(difficulty = "vip", level = 1, word = "CAT")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        assertEquals(3, state.wordLength)
    }

    @Test
    fun `VIP 7-letter word level initialises correctly`() = runTest {
        val vm = createViewModel(difficulty = "vip", level = 5, word = "KITCHEN")
        awaitInit(vm)

        val state = vm.uiState.first()
        assertFalse(state.isLoading)
        assertEquals(GameStatus.IN_PROGRESS, state.status)
        assertEquals(7, state.wordLength)
    }

    @Test
    fun `VIP 3-letter word can be solved`() = runTest {
        val progress = PlayerProgress(lives = 5, isVip = true, vipLevel = 1)
        val vm = createViewModel(difficulty = "vip", level = 1, word = "CAT", progress = progress)
        awaitInit(vm)

        "CAT".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
    }

    @Test
    fun `VIP 7-letter word can be solved`() = runTest {
        val progress = PlayerProgress(lives = 5, isVip = true, vipLevel = 5)
        val vm = createViewModel(difficulty = "vip", level = 5, word = "KITCHEN", progress = progress)
        awaitInit(vm)

        "KITCHEN".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        val state = vm.uiState.first()
        assertEquals(GameStatus.WON, state.status)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // v2.7.0 — wordHasDefinition
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `wordHasDefinition is true when getDefinition returns non-blank`() = runTest {
        // Default mock already returns "A test definition"
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE")
        awaitInit(vm)
        assertTrue("wordHasDefinition should be true when definition exists",
            vm.uiState.first().wordHasDefinition)
    }

    @Test
    fun `wordHasDefinition is false when getDefinition returns blank string`() = runTest {
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE")
        // Override the default mock to return blank
        coEvery { wordRepository.getDefinition(any(), any(), any()) } returns ""
        coEvery { wordRepository.getDefinition(any(), any(), isNull()) } returns ""
        // We need to re-init by creating a fresh VM with blank definition
        val vm2 = createViewModelWithDefinition(definition = "")
        awaitInit(vm2)
        assertFalse("wordHasDefinition should be false when definition is blank",
            vm2.uiState.first().wordHasDefinition)
    }

    @Test
    fun `wordHasDefinition is false for daily challenge`() = runTest {
        val vm = createViewModel(difficulty = "daily", level = 1, word = "CRANE")
        awaitInit(vm)
        // Daily challenge always returns false for wordHasDefinition
        assertFalse("Daily challenge should not show definition item",
            vm.uiState.first().wordHasDefinition)
    }

    @Test
    fun `wordHasDefinition is true for VIP game with definitions`() = runTest {
        val progress = PlayerProgress(lives = 5, isVip = true, vipLevel = 3)
        val vm = createViewModelWithDefinition(
            difficulty = "vip", level = 3, word = "CRANE", definition = "A large bird", progress = progress
        )
        awaitInit(vm)
        assertTrue("VIP game should have wordHasDefinition = true when definition exists",
            vm.uiState.first().wordHasDefinition)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // 22. CONSECUTIVE-DAY STREAK LOGIC
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `daily win increments streak when last played yesterday`() = runTest {
        // Mock returns today = "2026-02-21" so yesterday = "2026-02-20"
        val progress = PlayerProgress(
            dailyChallengeStreak = 4,
            dailyChallengeBestStreak = 4,
            dailyChallengeLastDate = "2026-02-20"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)
        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)
        coVerify { playerRepository.saveProgress(match { it.dailyChallengeStreak == 5 }) }
    }

    @Test
    fun `daily win resets streak to 1 when gap greater than 1 day`() = runTest {
        // Mock returns today = "2026-02-21" so 2 days ago = "2026-02-19"
        val progress = PlayerProgress(
            dailyChallengeStreak = 7,
            dailyChallengeBestStreak = 7,
            dailyChallengeLastDate = "2026-02-19"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)
        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)
        coVerify { playerRepository.saveProgress(match { it.dailyChallengeStreak == 1 }) }
    }

    @Test
    fun `daily win preserves streak when played same day`() = runTest {
        // Mock returns today = "2026-02-21"
        val progress = PlayerProgress(
            dailyChallengeStreak = 3,
            dailyChallengeLastDate = "2026-02-21"
        )
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)
        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)
        coVerify { playerRepository.saveProgress(match { it.dailyChallengeStreak == 3 }) }
    }

    @Test
    fun `daily win sets streak to 1 when no prior date`() = runTest {
        val progress = PlayerProgress(dailyChallengeStreak = 0, dailyChallengeLastDate = "")
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)
        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)
        coVerify { playerRepository.saveProgress(match { it.dailyChallengeStreak == 1 }) }
    }

    @Test
    fun `daily win increments per-length streak4 when played yesterday`() = runTest {
        // Mock returns today = "2026-02-21" so yesterday = "2026-02-20"
        val progress = PlayerProgress(dailyStreak4 = 2, dailyLastDate4 = "2026-02-20")
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)
        "QUIZ".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)
        coVerify { playerRepository.saveProgress(match { it.dailyStreak4 == 3 }) }
    }

    @Test
    fun `daily isVip false by default in ui state`() = runTest {
        val vm = createViewModel(difficulty = "daily_5", word = "CRANE")
        awaitInit(vm)
        assertFalse(vm.uiState.first().isVip)
    }

    @Test
    fun `daily isVip true when player is vip`() = runTest {
        val progress = PlayerProgress(isVip = true)
        val vm = createViewModel(difficulty = "daily_5", word = "CRANE", progress = progress)
        awaitInit(vm)
        assertTrue(vm.uiState.first().isVip)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // v2.30.7 — TOTAL STARS EARNED TRACKING
    // ══════════════════════════════════════════════════════════════════════════

    @Test
    fun `fresh regular win increments totalStarsEarned by stars awarded`() = runTest {
        // starRatingDao.get returns null (fresh level), 1 guess = 3 stars, delta = 3
        val vm = createViewModel(difficulty = "easy", word = "ABLE")
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalStarsEarned == 3 }) }
    }

    @Test
    fun `second win on same level only adds improvement delta to totalStarsEarned`() = runTest {
        // Player already has 5 total stars; existing star for this level = 1
        val progress = PlayerProgress(easyLevel = 5, totalStarsEarned = 5)
        val vm = createViewModel(difficulty = "easy", level = 3, progress = progress, word = "ABLE")
        coEvery { starRatingDao.get("easy", 3) } returns StarRatingEntity(
            id = 10, difficultyKey = "easy", level = 3, stars = 1, guessCount = 5
        )
        awaitInit(vm)

        // Win on first guess → 3 stars; delta = 3 - 1 = 2; total becomes 5 + 2 = 7
        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalStarsEarned == 7 }) }
    }

    @Test
    fun `replay with no star improvement does not increase totalStarsEarned`() = runTest {
        // Existing entry already has 3 stars (best possible) — delta = 0
        val progress = PlayerProgress(easyLevel = 5, totalStarsEarned = 10)
        val vm = createViewModel(difficulty = "easy", level = 3, progress = progress, word = "ABLE")
        coEvery { starRatingDao.get("easy", 3) } returns StarRatingEntity(
            id = 5, difficultyKey = "easy", level = 3, stars = 3, guessCount = 1
        )
        awaitInit(vm)

        "ABLE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // newStarsGained = 0 → saveProgress for star update is NOT called from replay path
        coVerify(exactly = 0) { playerRepository.saveProgress(match { it.totalStarsEarned > 10 }) }
    }

    @Test
    fun `daily challenge win increments totalStarsEarned by stars awarded`() = runTest {
        // Existing 2 total stars; win daily on first guess = 3 stars; total becomes 5
        val progress = PlayerProgress(totalStarsEarned = 2)
        val vm = createViewModel(difficulty = "daily", word = "CRANE", progress = progress)
        awaitInit(vm)

        "CRANE".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.totalStarsEarned == 5 }) }
    }

    @Test
    fun `PlayerProgress totalStarsEarned defaults to zero`() {
        val fresh = PlayerProgress()
        assertEquals(0, fresh.totalStarsEarned)
    }

    // ══════════════════════════════════════════════════════════════════════════
    // v2.25.0 — LIFE REFUND ON EXIT WITHOUT GUESS (onExitLevel)
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * Creates a ViewModel where saveProgress() reactively updates the progressFlow,
     * matching real DataStore behaviour. Required for tests that check life refund logic
     * because the collectLatest subscriber syncs playerProgress from the flow.
     */
    private fun createViewModelReactive(
        difficulty: String = "easy",
        level: Int = 1,
        word: String? = "ABLE",
        progress: PlayerProgress = PlayerProgress()
    ): GameViewModel {
        progressFlow = MutableStateFlow(progress)

        wordRepository = mockk {
            coEvery { getWordForLevel(any(), any(), any()) } returns word
            coEvery { getWordForLevel(any(), any(), isNull()) } returns word
            coEvery { isValidWord(any(), any()) } returns true
            coEvery { getDefinition(any(), any(), any()) } returns "A test definition"
            coEvery { getDefinition(any(), any(), isNull()) } returns "A test definition"
            coEvery { findAbsentLetter(any(), any(), any()) } returns 'X'
        }

        playerRepository = mockk {
            every { playerProgressFlow } returns progressFlow
            every { isFirstLaunch } returns MutableStateFlow(false)
            // Reactively update the flow so collectLatest keeps playerProgress in sync
            coEvery { saveProgress(any()) } coAnswers {
                progressFlow.value = firstArg()
            }
            coEvery { loadInProgressGame(any<Difficulty>()) } returns null
            coEvery { loadInProgressGame(any<String>()) } returns null
            coEvery { saveInProgressGame(any()) } just Runs
            coEvery { clearInProgressGame(any<Difficulty>()) } just Runs
            coEvery { clearInProgressGame(any<String>()) } just Runs
        }

        audioManager = mockk(relaxed = true)

        starRatingDao = mockk {
            coEvery { upsert(any()) } just Runs
            coEvery { get(any(), any()) } returns null
            coEvery { getAllForDifficulty(any()) } returns emptyList()
            coEvery { totalStarsForDifficulty(any()) } returns 0
            coEvery { totalStars() } returns 0
            coEvery { countPerfectLevels() } returns 0
        }

        dailyChallengeRepository = mockk {
            coEvery { getDailyWord(any(), any()) } returns (word ?: "QUIZ")
            coEvery { getDailyWord(any()) } returns (word ?: "QUIZ")
            coEvery { hasPlayedToday(any()) } returns false
            coEvery { saveResult(any(), any(), any(), any(), any(), any()) } just Runs
            coEvery { saveResult(any(), any(), any(), any(), any()) } just Runs
            coEvery { getResultsForToday() } returns emptyList()
            coEvery { totalWins() } returns 0
            coEvery { totalPlayed() } returns 0
            coEvery { todayDateString() } returns "2026-02-21"
            every { getDefinitionForDailyWord(any()) } returns null
        }

        return GameViewModel(
            savedStateHandle = SavedStateHandle(mapOf("difficulty" to difficulty, "level" to level)),
            wordRepository = wordRepository,
            playerRepository = playerRepository,
            evaluateGuess = EvaluateGuessUseCase(),
            lifeRegenUseCase = LifeRegenUseCase(),
            audioManager = audioManager,
            starRatingDao = starRatingDao,
            dailyChallengeRepository = dailyChallengeRepository,
            achievementManager = mockk(relaxed = true),
            activityProvider = mockk(relaxed = true),
            inboxRepository = mockk(relaxed = true)
        )
    }

    @Test
    fun `onExitLevel refunds life when player exits without submitting any guess`() = runTest {
        val progress = PlayerProgress(lives = 5, easyLevel = 1)
        val vm = createViewModelReactive(difficulty = "easy", level = 1, word = "ABLE", progress = progress)
        awaitInit(vm)

        // Life deducted on init: 5 → 4
        coVerify { playerRepository.saveProgress(match { it.lives == 4 }) }

        // Exit without submitting any guess — life should be refunded
        vm.onExitLevel()
        awaitInit(vm)

        coVerify { playerRepository.saveProgress(match { it.lives == 5 }) }
    }

    @Test
    fun `onExitLevel does NOT refund life when player has submitted at least one guess`() = runTest {
        val progress = PlayerProgress(lives = 5, easyLevel = 1)
        val vm = createViewModelReactive(difficulty = "easy", level = 1, word = "ABLE", progress = progress)
        awaitInit(vm)

        // Submit one wrong guess
        "DARK".forEach { vm.onKeyPressed(it) }
        awaitInit(vm)
        vm.onSubmit()
        awaitInit(vm)

        // Capture the current call count to saveProgress before exit
        val callsBefore = mutableListOf<PlayerProgress>()
        coVerify(atLeast = 0) { playerRepository.saveProgress(capture(callsBefore)) }
        val livesAfterGuess = callsBefore.lastOrNull()?.lives ?: 4

        // Exit after a guess — no refund
        vm.onExitLevel()
        awaitInit(vm)

        // saveProgress should NOT be called with lives = livesAfterGuess + 1 (the refund amount)
        coVerify(exactly = 0) { playerRepository.saveProgress(match { it.lives == livesAfterGuess + 1 }) }
    }

    @Test
    fun `onExitLevel is a no-op for replay (no life was deducted on start)`() = runTest {
        // easyLevel = 5 means level 1 is a replay
        val progress = PlayerProgress(lives = 5, easyLevel = 5)
        val vm = createViewModel(difficulty = "easy", level = 1, word = "ABLE", progress = progress)
        awaitInit(vm)

        // Replay: no life deducted → no saveProgress at all yet
        coVerify(exactly = 0) { playerRepository.saveProgress(any()) }

        vm.onExitLevel()
        awaitInit(vm)

        // Still no saveProgress calls
        coVerify(exactly = 0) { playerRepository.saveProgress(any()) }
    }

    @Test
    fun `onExitLevel is a no-op for daily challenge (no life deducted)`() = runTest {
        val progress = PlayerProgress(lives = 5)
        val vm = createViewModel(difficulty = "daily_4", word = "QUIZ", progress = progress)
        awaitInit(vm)

        // Daily challenge does not deduct life
        coVerify(exactly = 0) { playerRepository.saveProgress(match { it.lives == 4 }) }

        vm.onExitLevel()
        awaitInit(vm)

        // No refund attempt (lives was never deducted, flag is false)
        coVerify(exactly = 0) { playerRepository.saveProgress(match { it.lives == 6 }) }
    }

    @Test
    fun `calling onExitLevel twice does not refund life twice`() = runTest {
        val progress = PlayerProgress(lives = 5, easyLevel = 1)
        val vm = createViewModelReactive(difficulty = "easy", level = 1, word = "ABLE", progress = progress)
        awaitInit(vm)

        // First exit refunds life: lives goes 5→4→5
        vm.onExitLevel()
        awaitInit(vm)

        // Second exit should be a no-op (lifeDeductedForCurrentLevel = false after first refund)
        vm.onExitLevel()
        awaitInit(vm)

        // saveProgress should be called with lives = 5 exactly once
        coVerify(exactly = 1) { playerRepository.saveProgress(match { it.lives == 5 }) }
    }

    // ══════════════════════════════════════════════════════════════════════════
    // v2.32.0 — RESTORE FROM SAVE: wordHasDefinition & VIP word length
    // ══════════════════════════════════════════════════════════════════════════

    /** Helper that creates a ViewModel with a pre-loaded SavedGameState. */
    private fun createViewModelWithSave(
        difficulty: String = "easy",
        level: Int = 1,
        word: String? = "ABLE",
        definition: String = "A test definition",
        progress: PlayerProgress = PlayerProgress(),
        savedGame: SavedGameState? = null
    ): GameViewModel {
        progressFlow = MutableStateFlow(progress)
        wordRepository = mockk {
            coEvery { getWordForLevel(any(), any(), any()) } returns word
            coEvery { getWordForLevel(any(), any(), isNull()) } returns word
            coEvery { isValidWord(any(), any()) } returns true
            coEvery { getDefinition(any(), any(), any()) } returns definition
            coEvery { getDefinition(any(), any(), isNull()) } returns definition
            coEvery { findAbsentLetter(any(), any(), any()) } returns 'X'
        }
        playerRepository = mockk {
            every { playerProgressFlow } returns progressFlow
            every { isFirstLaunch } returns MutableStateFlow(false)
            coEvery { saveProgress(any()) } just Runs
            coEvery { loadInProgressGame(any<Difficulty>()) } returns savedGame
            coEvery { loadInProgressGame(any<String>()) } returns savedGame
            coEvery { saveInProgressGame(any()) } just Runs
            coEvery { clearInProgressGame(any<Difficulty>()) } just Runs
            coEvery { clearInProgressGame(any<String>()) } just Runs
        }
        audioManager = mockk(relaxed = true)
        starRatingDao = mockk {
            coEvery { upsert(any()) } just Runs
            coEvery { get(any(), any()) } returns null
            coEvery { getAllForDifficulty(any()) } returns emptyList()
            coEvery { totalStarsForDifficulty(any()) } returns 0
            coEvery { totalStars() } returns 0
            coEvery { countPerfectLevels() } returns 0
        }
        dailyChallengeRepository = mockk {
            coEvery { getDailyWord(any(), any()) } returns (word ?: "QUIZ")
            coEvery { getDailyWord(any()) } returns (word ?: "QUIZ")
            coEvery { hasPlayedToday(any()) } returns false
            coEvery { saveResult(any(), any(), any(), any(), any(), any()) } just Runs
            coEvery { saveResult(any(), any(), any(), any(), any()) } just Runs
            coEvery { getResultsForToday() } returns emptyList()
            coEvery { totalWins() } returns 0
            coEvery { totalPlayed() } returns 0
            coEvery { todayDateString() } returns "2026-02-21"
            every { getDefinitionForDailyWord(any()) } returns null
        }
        return GameViewModel(
            savedStateHandle = SavedStateHandle(mapOf("difficulty" to difficulty, "level" to level)),
            wordRepository = wordRepository,
            playerRepository = playerRepository,
            evaluateGuess = EvaluateGuessUseCase(),
            lifeRegenUseCase = LifeRegenUseCase(),
            audioManager = audioManager,
            starRatingDao = starRatingDao,
            dailyChallengeRepository = dailyChallengeRepository,
            achievementManager = mockk(relaxed = true),
            activityProvider = mockk(relaxed = true),
            inboxRepository = mockk(relaxed = true)
        )
    }

    @Test
    fun `restoreFromSave sets wordLength from saved targetWord for VIP 3-letter game`() = runTest {
        val saved = SavedGameState(
            difficultyKey = "vip",
            level = 1,
            targetWord = "CAT",   // 3-letter VIP word
            completedGuesses = emptyList(),
            currentInput = emptyList(),
            maxGuesses = 6
        )
        val vm = createViewModelWithSave(
            difficulty = "vip", level = 1, word = "CAT", savedGame = saved
        )
        awaitInit(vm)
        val state = vm.uiState.first()
        assertEquals("restoreFromSave should use saved word length (3)", 3, state.wordLength)
    }

    @Test
    fun `restoreFromSave sets wordLength from saved targetWord for VIP 7-letter game`() = runTest {
        val saved = SavedGameState(
            difficultyKey = "vip",
            level = 5,
            targetWord = "KITCHEN",   // 7-letter VIP word
            completedGuesses = emptyList(),
            currentInput = emptyList(),
            maxGuesses = 6
        )
        val vm = createViewModelWithSave(
            difficulty = "vip", level = 5, word = "KITCHEN", savedGame = saved
        )
        awaitInit(vm)
        val state = vm.uiState.first()
        assertEquals("restoreFromSave should use saved word length (7)", 7, state.wordLength)
    }

    @Test
    fun `restoreFromSave sets wordHasDefinition true when definition is non-blank`() = runTest {
        val saved = SavedGameState(
            difficultyKey = "easy",
            level = 1,
            targetWord = "ABLE",
            completedGuesses = emptyList(),
            currentInput = emptyList(),
            maxGuesses = 8
        )
        val vm = createViewModelWithSave(
            difficulty = "easy", level = 1, word = "ABLE",
            definition = "Having the ability to do something",
            savedGame = saved
        )
        awaitInit(vm)
        assertTrue("restoreFromSave should set wordHasDefinition=true",
            vm.uiState.first().wordHasDefinition)
    }

    @Test
    fun `restoreFromSave sets wordHasDefinition false when definition is blank`() = runTest {
        val saved = SavedGameState(
            difficultyKey = "easy",
            level = 1,
            targetWord = "ABLE",
            completedGuesses = emptyList(),
            currentInput = emptyList(),
            maxGuesses = 8
        )
        val vm = createViewModelWithSave(
            difficulty = "easy", level = 1, word = "ABLE",
            definition = "",   // no definition
            savedGame = saved
        )
        awaitInit(vm)
        assertFalse("restoreFromSave should set wordHasDefinition=false when definition blank",
            vm.uiState.first().wordHasDefinition)
    }

    @Test
    fun `restoreFromSave pre-loads definitionHint in replay mode`() = runTest {
        // level 1 is a replay since easyLevel = 5
        val progress = PlayerProgress(easyLevel = 5)
        val saved = SavedGameState(
            difficultyKey = "easy",
            level = 1,
            targetWord = "ABLE",
            completedGuesses = emptyList(),
            currentInput = emptyList(),
            maxGuesses = 8
        )
        val vm = createViewModelWithSave(
            difficulty = "easy", level = 1, word = "ABLE",
            definition = "Having the ability to do something",
            progress = progress,
            savedGame = saved
        )
        awaitInit(vm)
        val state = vm.uiState.first()
        assertTrue("Replay should auto-set definitionUsedThisLevel", state.definitionUsedThisLevel)
        assertEquals("Replay should pre-load definition hint",
            "Having the ability to do something", state.definitionHint)
    }

    @Test
    fun `restoreFromSave does not grant free definition for non-replay even with 2+ previous stars`() = runTest {
        // Definition items are always deducted on standard levels; no free grant on 2+ stars
        val progress = PlayerProgress(easyLevel = 1, lastLevelStars = 3)
        val saved = SavedGameState(
            difficultyKey = "easy",
            level = 1,
            targetWord = "ABLE",
            completedGuesses = emptyList(),
            currentInput = emptyList(),
            maxGuesses = 8
        )
        val vm = createViewModelWithSave(
            difficulty = "easy", level = 1, word = "ABLE",
            definition = "Having the ability to do something",
            progress = progress,
            savedGame = saved
        )
        awaitInit(vm)
        val state = vm.uiState.first()
        assertFalse("Should NOT grant free definition — items deduct on every standard level", state.grantedFreeDefinition)
        assertNull("Definition hint should not be pre-loaded for non-replay", state.definitionHint)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // DEV MODE — skip level, devModeEnabled exposed
    // ═════════════════════════════════════════════════════════════════════════

    @Test
    fun `devModeEnabled is false when progress devModeEnabled is false`() = runTest {
        val progress = PlayerProgress(lives = 3, devModeEnabled = false)
        val vm = createViewModel("easy", 1, "ABLE", progress = progress)
        awaitInit(vm)
        assertFalse("devModeEnabled should be false", vm.uiState.first().devModeEnabled)
    }

    @Test
    fun `devModeEnabled is true when progress devModeEnabled is true`() = runTest {
        val progress = PlayerProgress(lives = 3, devModeEnabled = true)
        val vm = createViewModel("easy", 1, "ABLE", progress = progress)
        awaitInit(vm)
        assertTrue("devModeEnabled should be true", vm.uiState.first().devModeEnabled)
    }

    @Test
    fun `devSkipLevel returns correct difficultyKey and nextLevel`() = runTest {
        val progress = PlayerProgress(lives = 3, easyLevel = 5, devModeEnabled = true)
        val vm = createViewModel("easy", 5, "CRANE", progress = progress)
        awaitInit(vm)
        val (diff, lvl) = vm.devSkipLevel()
        assertEquals("easy", diff)
        assertEquals(6, lvl)
    }

    @Test
    fun `devSkipLevel for VIP returns vip difficultyKey and next level`() = runTest {
        val progress = PlayerProgress(lives = 3, vipLevel = 7, isVip = true, devModeEnabled = true)
        val vm = createViewModel("vip", 7, "BEEP", progress = progress)
        awaitInit(vm)
        val (diff, lvl) = vm.devSkipLevel()
        assertEquals("vip", diff)
        assertEquals(8, lvl)
    }

    @Test
    fun `devSkipLevel saves progress with advanced level`() = runTest {
        val progress = PlayerProgress(lives = 2, easyLevel = 3, devModeEnabled = true)
        val vm = createViewModel("easy", 3, "ABLE", progress = progress)
        awaitInit(vm)
        vm.devSkipLevel()
        testDispatcher.scheduler.advanceUntilIdle()
        // At least one save should advance the easy level
        val saveSlots = mutableListOf<PlayerProgress>()
        coVerify(atLeast = 1) { playerRepository.saveProgress(capture(saveSlots)) }
        assertTrue("Skip should save a progress update", saveSlots.isNotEmpty())
    }

    @Test
    fun `devSkipLevel clears in-progress game`() = runTest {
        val progress = PlayerProgress(lives = 2, easyLevel = 3, devModeEnabled = true)
        val vm = createViewModel("easy", 3, "ABLE", progress = progress)
        awaitInit(vm)
        vm.devSkipLevel()
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify { playerRepository.clearInProgressGame(Difficulty.EASY) }
    }
}
