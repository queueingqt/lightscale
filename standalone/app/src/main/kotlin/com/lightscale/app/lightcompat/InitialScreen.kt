package com.lightscale.app.lightcompat

// The real com.thelightphone.sdk.InitialScreen is discovered by a KSP processor that is part
// of the constrained Light SDK tool-build plugin (see ../../../../../../../docs/lightscale/SDK-CONSTRAINTS.md)
// — not available here. This app's LightActivity instead names its initial screen directly
// (see LightActivity.kt), so this annotation is kept only so every ported screen file's
// `@InitialScreen class HomeScreen(...)` still compiles unchanged; it has no processor and no
// runtime effect.

import androidx.annotation.Keep

@Keep
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class InitialScreen
