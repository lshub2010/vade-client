# AndroidLiquidGlass catalog controls

Copyright 2025 Kyant. Apache License 2.0; full upstream license in [LICENSE](LICENSE).
Source: [Kyant0/AndroidLiquidGlass tag 2.0.2](https://github.com/Kyant0/AndroidLiquidGlass/tree/e09a0cb02de6d566c9de0070fcd3329d759ea005),
pinned to commit `e09a0cb02de6d566c9de0070fcd3329d759ea005`.

These are the upstream catalog components and helpers, not classes exported by the
published backdrop-android AAR. The package names are retained for clear ownership.
All common sources below originate under
`app/src/commonMain/kotlin/com/kyant/backdrop/catalog/`.

- `components/LiquidBottomTab.kt`, `utils/DampedDragAnimation.kt`,
  `utils/DragGestureInspector.kt` and `utils/InteractiveHighlight.kt`: unmodified.
- `components/LiquidBottomTabs.kt`: Vade theme colors, per-glyph accent and contrast,
  font-responsive height, reduced motion and keyboard support, resize/RTL state,
  tap-on-selected behavior and avoiding duplicate route dispatch. Original three-layer
  rendering, optics, hidden ink capture and spring gestures retained.
- `components/LiquidButton.kt`: use 12dp side padding to fit a 24dp icon in a 48dp target,
  minimum height for large type, shared press feedback, disabled and blur-only support.
- `components/LiquidToggle.kt`: upstream track, refracting thumb and damped spring;
  Vade track/ink colors and adjustable track/thumb height with unchanged drag travel,
  disabled, blur-only and reduced-motion paths. The parent owns
  tap/keyboard/semantics. Horizontal drag uses touch slop and does not commit on
  scroll or cancellation; checked state is always sourced from the caller.
- `utils/Coroutines.kt`: Android implementation from the matching `app/src/androidMain`
  path. Omitted KMP actual keyword; explicitly aliased kotlinx.coroutines.android.awaitFrame.
- `../VadeGlass.kt`: embeds the AlphaMask shader from
  `destinations/ProgressiveBlurContent.kt`, with Vade's surrounding header and compatibility
  path. It is a demonstration from the upstream app, not an upstream TopBar component.

The upstream catalog has no LiquidTextField. Vade uses the separate Kyant backdrop
library on real editing controls. In-flow controls use a uniform CanvasBackdrop rather
than attempting to sample a parent layer as it is recording that same control.
