package com.example.usbkeypad

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.example.usbkeypad.USB_PERMISSION"
        private const val MAX_DIGITS = 32
    }

    private lateinit var usbManager: UsbManager
    private var serialPort: UsbSerialPort? = null
    private var usbConnection: android.hardware.usb.UsbDeviceConnection? = null

    private lateinit var display: TextView
    private lateinit var status: TextView
    private lateinit var baudSpinner: Spinner
    private lateinit var delaySpinner: Spinner
    private lateinit var connectButton: Button
    private lateinit var sendButton: Button

    private val digits = StringBuilder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val sending = AtomicBoolean(false)
    private var receiverRegistered = false

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) openSerialPort()
                    else setStatus("مجوز USB داده نشد")
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    closeSerial()
                    setStatus("مبدل USB جدا شد")
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    setStatus("مبدل USB وصل شد؛ اتصال را بزنید")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        buildUi()
        registerUsbReceiver()
        setStatus("آماده؛ مبدل CH340 را با OTG وصل کنید")
    }

    private fun buildUi() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setBackgroundColor(0xFFF4F6F8.toInt())
        }

        val title = TextView(this).apply {
            text = "صفحه‌کلید سریال USB"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(0xFF17212B.toInt())
            setPadding(0, dp(4), 0, dp(14))
        }
        page.addView(title)

        display = TextView(this).apply {
            text = ""
            textSize = 30f
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setTextColor(0xFF101820.toInt())
            setBackgroundColor(0xFFFFFFFF.toInt())
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(64)
            isSingleLine = true
        }
        page.addView(display, matchWidth())

        val settingsTitle = TextView(this).apply {
            text = "تنظیمات ارتباط"
            textSize = 16f
            setTextColor(0xFF263238.toInt())
            setPadding(0, dp(14), 0, dp(4))
        }
        page.addView(settingsTitle)

        val settingsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        baudSpinner = Spinner(this)
        baudSpinner.adapter = spinnerAdapter(listOf("9600", "19200", "38400", "57600", "115200"))
        baudSpinner.setSelection(0)
        delaySpinner = Spinner(this)
        delaySpinner.adapter = spinnerAdapter(listOf("0 ms", "20 ms", "50 ms", "100 ms", "200 ms"))
        delaySpinner.setSelection(2)

        val baudColumn = labeledColumn("Baud Rate", baudSpinner)
        val delayColumn = labeledColumn("فاصله ارسال", delaySpinner)
        settingsRow.addView(baudColumn, LinearLayout.LayoutParams(0, dp(68), 1f))
        settingsRow.addView(delayColumn, LinearLayout.LayoutParams(0, dp(68), 1f))
        page.addView(settingsRow)

        connectButton = Button(this).apply {
            text = "اتصال به USB"
            setOnClickListener { requestUsbConnection() }
        }
        page.addView(connectButton, matchWidth())

        val keypad = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("*", "0", "#")
        )
        rows.forEach { rowKeys ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowKeys.forEach { key ->
                val button = Button(this).apply {
                    text = key
                    textSize = 25f
                    isAllCaps = false
                    minHeight = dp(62)
                    setOnClickListener { onKeyPressed(key) }
                }
                val params = LinearLayout.LayoutParams(0, dp(66), 1f)
                params.setMargins(dp(4), dp(3), dp(4), dp(3))
                row.addView(button, params)
            }
            keypad.addView(row)
        }
        page.addView(keypad)

        sendButton = Button(this).apply {
            text = "ارسال شماره  (#)"
            textSize = 17f
            setOnClickListener { sendNumber() }
        }
        // The # key itself sends. This visible button is a convenient duplicate action.
        page.addView(sendButton, matchWidth())

        status = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(0xFF455A64.toInt())
            setPadding(0, dp(10), 0, dp(4))
        }
        page.addView(status, matchWidth())

        val note = TextView(this).apply {
            text = "برای پاک کردن همه ارقام، * را لمس کنید. ارسال با # انجام می‌شود و در پایان CR (0x0D) فرستاده می‌شود."
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(0xFF607D8B.toInt())
            setPadding(0, dp(4), 0, 0)
        }
        page.addView(note, matchWidth())

        val scroll = ScrollView(this).apply { addView(page) }
        setContentView(scroll)
    }

    private fun labeledColumn(label: String, spinner: Spinner): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val text = TextView(this).apply {
            this.text = label
            textSize = 12f
            setTextColor(0xFF455A64.toInt())
        }
        col.addView(text)
        col.addView(spinner)
        return col
    }

    private fun spinnerAdapter(items: List<String>): ArrayAdapter<String> =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, items).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun onKeyPressed(key: String) {
        if (sending.get()) return
        when (key) {
            "*" -> {
                digits.clear()
                updateDisplay()
                setStatus("ورودی پاک شد")
            }
            "#" -> sendNumber()
            else -> {
                if (digits.length < MAX_DIGITS) {
                    digits.append(key)
                    updateDisplay()
                } else {
                    Toast.makeText(this, "حداکثر $MAX_DIGITS رقم", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun updateDisplay() {
        display.text = digits.toString()
    }

    private fun requestUsbConnection() {
        if (serialPort?.isOpen == true) {
            closeSerial()
            setStatus("اتصال USB قطع شد")
            connectButton.text = "اتصال به USB"
            return
        }

        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        if (drivers.isEmpty()) {
            setStatus("مبدل USB سریال پیدا نشد")
            return
        }

        val driver = drivers.first()
        val device = driver.device
        if (usbManager.hasPermission(device)) {
            openSerialPort()
        } else {
            val permissionIntent = PendingIntent.getBroadcast(
                this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            usbManager.requestPermission(device, permissionIntent)
            setStatus("منتظر مجوز USB...")
        }
    }

    private fun openSerialPort() {
        try {
            val driver = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
                .firstOrNull() ?: run {
                    setStatus("درایور سریال پیدا نشد")
                    return
                }
            val connection = usbManager.openDevice(driver.device) ?: run {
                setStatus("باز کردن USB ناموفق بود")
                return
            }
            val port = driver.ports.first()
            port.open(connection)
            val baud = baudSpinner.selectedItem.toString().toInt()
            port.setParameters(
                baud,
                8,
                UsbSerialPort.STOPBITS_1,
                UsbSerialPort.PARITY_NONE
            )
            serialPort = port
            usbConnection = connection
            connectButton.text = "قطع اتصال USB"
            setStatus("متصل شد؛ ${baud} baud، 8N1")
        } catch (e: Exception) {
            closeSerial()
            setStatus("خطای اتصال: ${e.message ?: "نامشخص"}")
        }
    }

    private fun sendNumber() {
        if (sending.get()) return
        if (digits.isEmpty()) {
            setStatus("ابتدا عددی وارد کنید")
            return
        }
        val port = serialPort
        if (port == null || !port.isOpen) {
            setStatus("ابتدا مبدل USB را متصل کنید")
            return
        }

        val payload = digits.toString()
        val delayMs = delaySpinner.selectedItem.toString().substringBefore(" ").toLong()
        if (!sending.compareAndSet(false, true)) return
        setStatus("در حال ارسال...")
        setKeypadEnabled(false)

        worker.execute {
            try {
                for (ch in payload) {
                    port.write(byteArrayOf(ch.code.toByte()), 1000)
                    if (delayMs > 0) Thread.sleep(delayMs)
                }
                port.write(byteArrayOf(0x0D), 1000) // CR
                mainHandler.post {
                    digits.clear()
                    updateDisplay()
                    setStatus("ارسال کامل شد: $payload + CR")
                }
            } catch (e: Exception) {
                mainHandler.post { setStatus("خطا هنگام ارسال: ${e.message ?: "USB"}") }
            } finally {
                sending.set(false)
                mainHandler.post { setKeypadEnabled(true) }
            }
        }
    }

    private fun setKeypadEnabled(enabled: Boolean) {
        sendButton.isEnabled = enabled
        // All keypad buttons are children of the keypad container.
        val root = (display.parent as? LinearLayout)
        root?.let { setChildrenEnabled(it, enabled) }
        connectButton.isEnabled = enabled
        baudSpinner.isEnabled = enabled
        delaySpinner.isEnabled = enabled
    }

    private fun setChildrenEnabled(view: LinearLayout, enabled: Boolean) {
        for (i in 0 until view.childCount) {
            val child = view.getChildAt(i)
            child.isEnabled = enabled
            if (child is LinearLayout) setChildrenEnabled(child, enabled)
        }
    }

    private fun setStatus(message: String) {
        if (::status.isInitialized) status.text = message
    }

    private fun closeSerial() {
        try { serialPort?.close() } catch (_: Exception) {}
        try { usbConnection?.close() } catch (_: Exception) {}
        serialPort = null
        usbConnection = null
        if (::connectButton.isInitialized) connectButton.text = "اتصال به USB"
    }

    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(usbReceiver, filter)
        }
        receiverRegistered = true
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )

    override fun onDestroy() {
        closeSerial()
        if (receiverRegistered) {
            try { unregisterReceiver(usbReceiver) } catch (_: Exception) {}
        }
        worker.shutdownNow()
        super.onDestroy()
    }
}
