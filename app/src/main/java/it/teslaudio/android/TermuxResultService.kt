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
        val stderr=bundle?.getString("stderr").orEmpty()
        val stdout=bundle?.getString("stdout").orEmpty()
        val errMsg=bundle?.getString("errmsg").orEmpty()
        val err=listOf("Termux: $errMsg", "stderr: $stderr", "stdout: $stdout")
            .filter { it.substringAfter(": ").isNotBlank() }.joinToString("\n").takeLast(6000)
        val kind=intent?.getStringExtra("kind")?:"unknown"
        val requestId=intent?.getStringExtra("request_id").orEmpty()
        getSharedPreferences("execution",MODE_PRIVATE).edit()
            .putString("kind",kind).putString("request_id",requestId)
            .putInt("exit",exit).putInt("internal_error",internalError)
            .putString("detail",err).putLong("at",System.currentTimeMillis()).apply()
        sendBroadcast(Intent("it.teslaudio.android.TERMUX_RESULT").setPackage(packageName))
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
