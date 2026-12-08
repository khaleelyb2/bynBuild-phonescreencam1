package com.example.phonescreenwebcam

import android.app.*
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import kotlin.math.max

class ScreenCaptureService:Service() {
 private var projection:MediaProjection?=null
 private var virtualDisplay:VirtualDisplay?=null
 private var reader:ImageReader?=null
 private var socket:Socket?=null
 private var output:DataOutputStream?=null
 private var thread:HandlerThread?=null
 private var lastFrame=0L
 override fun onBind(intent:Intent?):IBinder?=null
 override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
  createChannel()
  startForeground(11,notification("Connecting to PC…"))
  val result=intent?.getIntExtra("resultCode",ActivityResult.RESULT_CANCELED)?:ActivityResult.RESULT_CANCELED
  @Suppress("DEPRECATION") val data=intent?.getParcelableExtra<Intent>("projectionData")
  val host=intent?.getStringExtra("host") ?: ""
  val port=intent?.getIntExtra("port",8080) ?: 8080
  if(data==null || host.isBlank()) { stopSelf(); return START_NOT_STICKY }
  Thread {
   try {
    socket=Socket().apply { connect(InetSocketAddress(host,port),5000); tcpNoDelay=true }
    output=DataOutputStream(BufferedOutputStream(socket!!.getOutputStream()))
    val manager=getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    projection=manager.getMediaProjection(result,data)
    beginCapture()
    getSystemService(NotificationManager::class.java).notify(11,notification("Sharing screen with $host"))
   } catch(e:Exception) { getSystemService(NotificationManager::class.java).notify(11,notification("Connection failed: ${e.message}")); stopSelf() }
  }.start()
  return START_NOT_STICKY
 }
 private fun beginCapture() {
  val metrics=DisplayMetrics()
  @Suppress("DEPRECATION") (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
  val scale=minOf(1.0,1280.0/max(metrics.widthPixels,metrics.heightPixels))
  val width=((metrics.widthPixels*scale).toInt().coerceAtLeast(2)/2)*2
  val height=((metrics.heightPixels*scale).toInt().coerceAtLeast(2)/2)*2
  thread=HandlerThread("ProjectionFrames").also{it.start()}
  val handler=Handler(thread!!.looper)
  reader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2)
  reader!!.setOnImageAvailableListener({ r ->
   val now=System.currentTimeMillis()
   if(now-lastFrame<66) { r.acquireLatestImage()?.close(); return@setOnImageAvailableListener }
   lastFrame=now
   val image=r.acquireLatestImage() ?: return@setOnImageAvailableListener
   try { writeFrame(image) } catch(_:Exception) { stopSelf() } finally { image.close() }
  },handler)
  projection?.registerCallback(object:MediaProjection.Callback(){ override fun onStop(){stopSelf()} },handler)
  virtualDisplay=projection?.createVirtualDisplay("PhoneScreen",width,height,metrics.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader!!.surface,null,handler)
 }
 private fun writeFrame(image:Image) {
  val p=image.planes[0]; val buffer:ByteBuffer=p.buffer
  val paddedWidth=image.width+(p.rowStride-p.pixelStride*image.width)/p.pixelStride
  val padded=Bitmap.createBitmap(paddedWidth,image.height,Bitmap.Config.ARGB_8888)
  buffer.rewind(); padded.copyPixelsFromBuffer(buffer)
  val cropped=Bitmap.createBitmap(padded,0,0,image.width,image.height); padded.recycle()
  val bytes=java.io.ByteArrayOutputStream()
  cropped.compress(Bitmap.CompressFormat.JPEG,72,bytes); cropped.recycle()
  val frame=bytes.toByteArray()
  if(frame.isEmpty() || frame.size>8*1024*1024) return
  synchronized(this) { output?.apply { writeInt(frame.size); write(frame); flush() } ?: throw IllegalStateException("PC disconnected") }
 }
 private fun createChannel() {
  if(Build.VERSION.SDK_INT>=26) getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("screen_stream","Screen sharing",NotificationManager.IMPORTANCE_LOW))
 }
 private fun notification(text:String)=NotificationCompat.Builder(this,"screen_stream").setSmallIcon(android.R.drawable.presence_video_online).setContentTitle("Phone Screen Webcam").setContentText(text).setOngoing(true).build()
 override fun onDestroy() {
  virtualDisplay?.release(); reader?.close(); projection?.stop()
  try{output?.close()}catch(_:Exception){}; try{socket?.close()}catch(_:Exception){}
  thread?.quitSafely(); super.onDestroy()
 }
 private object ActivityResult { const val RESULT_CANCELED=0 }
}
