package ru.rainedev.sirinmusic.playback

/** Решение, можно ли начать трек: онлайн всегда пробуем сеть, офлайн — только полный кеш. */
fun canStartTrack(online: Boolean, fullyCached: Boolean, cacheEnabled: Boolean): Boolean =
    online || (cacheEnabled && fullyCached) || fullyCached
