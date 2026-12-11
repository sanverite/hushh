package app.neel

/**
 * Whether this is the iPhone app. Screens share their layout and Neel's own look; only the system
 * parts differ: iOS gets its tab bar, back chevron, action sheet and switch, Android its own.
 */
internal expect val isIos: Boolean
