package com.example.livetv

import android.app.Application
import com.example.livetv.data.StorageUpgrade

class SlothApp : Application(), coil.ImageLoaderFactory {
    override fun newImageLoader() = PictureAddresses(this).newImageLoader()

    override fun onCreate() {
        super.onCreate()
        com.example.livetv.ai.AiUsage.init(this)
        com.example.livetv.data.Catchup.init(this)
        StorageUpgrade.run(this)
    }
}
