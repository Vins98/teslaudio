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
        val at=System.currentTimeMillis()
        if(requestId.isNotBlank()) {
            val results=getSharedPreferences("execution_by_id",MODE_PRIVATE)
            val record=org.json.JSONObject().put("kind",kind).put("request_id",requestId)
                .put("exit",exit).put("internal_error",internalError).put("detail",err).put("at",at)
            val edit=results.edit().putString(requestId,record.toString())
            // Bound storage for callbacks from superseded commands.
            results.all.forEach { (id,value) ->
                val timestamp=runCatching { org.json.JSONObject(value as String).optLong("at") }.getOrDefault(0L)
                if(id!=requestId && at-timestamp>24*60*60*1000L) edit.remove(id)
            }
            edit.commit()
        }
        getSharedPreferences("execution",MODE_PRIVATE).edit()
            .putString("kind",kind).putString("request_id",requestId)
            .putInt("exit",exit).putInt("internal_error",internalError)
            .putString("detail",err).putLong("at",at).apply()
        sendBroadcast(Intent("it.teslaudio.android.TERMUX_RESULT").setPackage(packageName))
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
