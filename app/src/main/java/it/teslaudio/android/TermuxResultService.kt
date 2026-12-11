package it.teslaudio.android

import android.app.Service
import android.content.Intent
import android.os.IBinder

class TermuxResultService:Service() {
    override fun onBind(intent:Intent?):IBinder? = null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val bundle=intent?.getBundleExtra("result")
        val exit=bundle?.getInt("exitCode",-999) ?: -999
        val internalError=bundle?.getInt("err",-1) ?: -1
        val err=((bundle?.getString("stderr")?: "") + " " + (bundle?.getString("errmsg")?: "")).takeLast(1200)
        val kind=intent?.getStringExtra("kind")?:"unknown"
        getSharedPreferences("execution",MODE_PRIVATE).edit()
            .putString("kind",kind).putInt("exit",exit).putInt("internal_error",internalError)
            .putString("detail",err).putLong("at",System.currentTimeMillis()).apply()
        sendBroadcast(Intent("it.teslaudio.android.TERMUX_RESULT").setPackage(packageName))
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
