package app.yadro.assistant

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        ctx = this
        Store.init(this)
        Voice.init(this)
    }

    companion object {
        lateinit var ctx: App
    }
}
