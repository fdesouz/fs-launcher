package com.fabio.carlauncher

import android.Manifest
import android.app.*
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build

object LauncherForeground {
    fun preflight(c: Context): String? {
        if(c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)return "Conceda localização precisa."
        return try {
            if(!(c.getSystemService(Context.LOCATION_SERVICE) as LocationManager).isProviderEnabled(LocationManager.GPS_PROVIDER)) "Ative o GPS e tente novamente." else null
        } catch(e: Exception) { LauncherErrorLog.record(c,"Verificação de GPS",e);"Não foi possível consultar o GPS." }
    }
    fun promote(s: Service,id: Int,n: Notification) {
        if(Build.VERSION.SDK_INT>=29)s.startForeground(id,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else s.startForeground(id,n)
    }
    fun failAndStop(s: Service,id: Int,promoted: Boolean,error: Throwable) {
        LauncherErrorLog.record(s,"Inicialização do serviço ${s.javaClass.simpleName}",error)
        if(!promoted && s.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED) {
            try {
                val channel="fs_service_start_failure"
                (s.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(NotificationChannel(channel,"Falhas de inicialização",NotificationManager.IMPORTANCE_LOW))
                val n=Notification.Builder(s,channel).setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentTitle("FS-Launcher").setContentText("Encerrando serviço que não pôde iniciar.").build()
                promote(s,id,n)
            } catch(fallback: Exception) { LauncherErrorLog.record(s,"Falha também na notificação de recuperação",fallback) }
        }
        s.stopSelf()
    }
}
