package com.example.phonescreenwebcam

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
 private lateinit var host: EditText
 private lateinit var port: EditText
 private lateinit var status: TextView
 private lateinit var start: Button
 private lateinit var stop: Button
 private val requestCode = 901
 override fun onCreate(savedInstanceState: Bundle?) {
  super.onCreate(savedInstanceState); setContentView(R.layout.activity_main)
  host=findViewById(R.id.host); port=findViewById(R.id.port); status=findViewById(R.id.status)
  start=findViewById(R.id.start); stop=findViewById(R.id.stop)
  start.setOnClickListener {
   val portNumber = port.text.toString().toIntOrNull()
   if(host.text.isBlank() || portNumber == null || portNumber !in 1..65535) {
    Toast.makeText(this,"Enter a valid PC IP and port",Toast.LENGTH_LONG).show(); return@setOnClickListener
   }
   val mgr=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
   startActivityForResult(mgr.createScreenCaptureIntent(),requestCode)
  }
  stop.setOnClickListener { stopService(Intent(this,ScreenCaptureService::class.java)); setUi(false,"Stopped") }
 }
 @Deprecated("Uses Activity result API for broad compatibility")
 override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
  super.onActivityResult(requestCode,resultCode,data)
  if(requestCode!=this.requestCode) return
  if(resultCode!=Activity.RESULT_OK || data==null) { setUi(false,"Screen capture permission denied"); return }
  val i=Intent(this,ScreenCaptureService::class.java).apply {
   putExtra("resultCode",resultCode); putExtra("projectionData",data)
   putExtra("host",host.text.toString().trim()); putExtra("port",port.text.toString().toInt())
  }
  startForegroundService(i); setUi(true,"Starting stream…")
 }
 private fun setUi(running:Boolean,message:String) { status.text="Status: $message"; start.isEnabled=!running; stop.isEnabled=running }
}
