package app.dashline.ride

import app.dashline.aa.AndroidAutoLink
import app.dashline.dash.FrameSource

/** Android Auto's map whenever it projects; our own turn card otherwise, so the dash is never blank. */
class DashFrameSource(
    private val androidAuto: AndroidAutoLink,
    private val card: TurnCardSource,
) : FrameSource {
    override fun start() {
        card.start()
        androidAuto.start()
    }

    override fun latestFrame(): ByteArray? = androidAuto.latestFrame() ?: card.latestFrame()

    override fun resizeOutput(width: Int, height: Int) {
        card.resizeOutput(width, height)
        androidAuto.resizeOutput(width, height)
    }

    override fun stop() {
        androidAuto.stop()
        card.stop()
    }
}
