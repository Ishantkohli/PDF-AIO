package com.example.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import com.example.ui.AppScreen

/**
 * Centralized Material 3 Compose Navigation Animation specs for PDF (AIO).
 * Provides smooth shared-axis transitions between the Legal/Terms gate,
 * the in-app Legal & Privacy Center, and the main document library & PDF viewer.
 */
object NavigationTransitions {

    private val PRIMARY_TABS = setOf(
        AppScreen.HOME,
        AppScreen.CONVERSION_HUB,
        AppScreen.SIGNATURE_VAULT,
        AppScreen.SUPPORT,
        AppScreen.CREDITS,
        AppScreen.FEEDBACK
    )

    private val DETAIL_AND_VIEWER_SCREENS = setOf(
        AppScreen.READER,
        AppScreen.TXT_VIEWER,
        AppScreen.LEGAL_CENTER,
        AppScreen.SCANNER,
        AppScreen.TOOLS,
        AppScreen.PAGE_MANAGER,
        AppScreen.PDF_DIFF
    )

    /**
     * Transition between the first-launch / post-update Terms & Conditions gate
     * (`requiresLegalConsent == true`) and the main document viewer workspace (`false`).
     */
    fun legalConsentToMainSpec(): AnimatedContentTransitionScope<Boolean>.() -> ContentTransform = {
        val enteringMainWorkspace = targetState == false
        if (enteringMainWorkspace) {
            (
                fadeIn(animationSpec = tween(durationMillis = 420, delayMillis = 50, easing = FastOutSlowInEasing)) +
                    slideInVertically(animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing)) { height ->
                        (height * 0.06f).toInt()
                    } +
                    scaleIn(
                        initialScale = 0.96f,
                        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing)
                    )
                ) togetherWith (
                fadeOut(animationSpec = tween(durationMillis = 260, easing = FastOutLinearInEasing)) +
                    slideOutVertically(animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)) { height ->
                        -(height * 0.04f).toInt()
                    } +
                    scaleOut(
                        targetScale = 1.02f,
                        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)
                    )
                ) using SizeTransform(clip = false)
        } else {
            (
                fadeIn(animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing)) +
                    scaleIn(initialScale = 1.02f, animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing))
                ) togetherWith fadeOut(animationSpec = tween(durationMillis = 220, easing = FastOutLinearInEasing)) using
                SizeTransform(clip = false)
        }
    }

    /**
     * Directional transition spec across all [AppScreen] destinations, ensuring smooth
     * forward/back shared-axis navigation between Terms/Settings, Home, and the PDF Reader.
     */
    fun appScreenSpec(): AnimatedContentTransitionScope<AppScreen>.() -> ContentTransform = {
        val enteringDetailOrViewer = targetState in DETAIL_AND_VIEWER_SCREENS && initialState !in DETAIL_AND_VIEWER_SCREENS
        val returningFromDetailOrViewer = initialState in DETAIL_AND_VIEWER_SCREENS && targetState in PRIMARY_TABS
        val switchingDetailOrViewer = initialState in DETAIL_AND_VIEWER_SCREENS && targetState in DETAIL_AND_VIEWER_SCREENS

        when {
            enteringDetailOrViewer || switchingDetailOrViewer -> {
                (
                    fadeIn(animationSpec = tween(durationMillis = 340, delayMillis = 40, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing)) { width ->
                            (width * 0.14f).toInt()
                        } +
                        scaleIn(initialScale = 0.97f, animationSpec = tween(durationMillis = 340, easing = FastOutSlowInEasing))
                    ) togetherWith (
                    fadeOut(animationSpec = tween(durationMillis = 220, easing = FastOutLinearInEasing)) +
                        slideOutHorizontally(animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing)) { width ->
                            -(width * 0.08f).toInt()
                        }
                    ) using SizeTransform(clip = false)
            }
            returningFromDetailOrViewer -> {
                (
                    fadeIn(animationSpec = tween(durationMillis = 320, delayMillis = 40, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing)) { width ->
                            -(width * 0.08f).toInt()
                        }
                    ) togetherWith (
                    fadeOut(animationSpec = tween(durationMillis = 220, easing = FastOutLinearInEasing)) +
                        slideOutHorizontally(animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)) { width ->
                            (width * 0.14f).toInt()
                        } +
                        scaleOut(targetScale = 0.97f, animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing))
                    ) using SizeTransform(clip = false)
            }
            else -> {
                // Smooth crossfade + subtle scale for top-level bottom bar destinations
                (
                    fadeIn(animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing)) +
                        scaleIn(initialScale = 0.985f, animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing))
                    ) togetherWith fadeOut(animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing)) using
                    SizeTransform(clip = false)
            }
        }
    }

    /**
     * Master-detail horizontal shared-axis transition inside Legal & Privacy Center.
     */
    fun <T> legalDetailSpec(): AnimatedContentTransitionScope<T?>.() -> ContentTransform = {
        val isOpeningDetail = targetState != null
        if (isOpeningDetail) {
            (
                fadeIn(animationSpec = tween(durationMillis = 300, delayMillis = 30, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing)) { width ->
                        (width * 0.12f).toInt()
                    }
                ) togetherWith (
                fadeOut(animationSpec = tween(durationMillis = 200, easing = FastOutLinearInEasing)) +
                    slideOutHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { width ->
                        -(width * 0.06f).toInt()
                    }
                ) using SizeTransform(clip = false)
        } else {
            (
                fadeIn(animationSpec = tween(durationMillis = 280, delayMillis = 30, easing = FastOutSlowInEasing)) +
                    slideInHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { width ->
                        -(width * 0.06f).toInt()
                    }
                ) togetherWith (
                fadeOut(animationSpec = tween(durationMillis = 200, easing = FastOutLinearInEasing)) +
                    slideOutHorizontally(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { width ->
                        (width * 0.12f).toInt()
                    }
                ) using SizeTransform(clip = false)
        }
    }

    fun bottomBarEnter(): EnterTransition =
        slideInVertically(animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)) { it } +
            fadeIn(animationSpec = tween(durationMillis = 240, easing = FastOutSlowInEasing))

    fun bottomBarExit(): ExitTransition =
        slideOutVertically(animationSpec = tween(durationMillis = 220, easing = FastOutLinearInEasing)) { it } +
            fadeOut(animationSpec = tween(durationMillis = 180, easing = FastOutLinearInEasing))
}
