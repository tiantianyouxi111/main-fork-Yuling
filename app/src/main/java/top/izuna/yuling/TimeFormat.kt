// Shared playback time formatting (m:ss).
package top.izuna.yuling

fun formatTime(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toInt()
    return "%d:%02d".format(total / 60, total % 60)
}