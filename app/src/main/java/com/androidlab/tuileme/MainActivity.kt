package com.androidlab.tuileme

import android.content.Intent
import android.os.Bundle
import com.androidlab.tuileme.data.OtaRepository
import com.androidlab.tuileme.ui.AgreementActivity
import com.androidlab.tuileme.ui.BaseActivity
import com.androidlab.tuileme.ui.CarDashboardActivity
import com.androidlab.tuileme.ui.EyePickActivity
import com.androidlab.tuileme.ui.PhoneDashboardActivity

/**
 * 冷启动路由器，不绘制任何内容。
 * 协议 -> 绑车 -> 对应形态的主界面。所有真实界面都是独立 Activity，避免状态机堆在一个类里。
 */
class MainActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = OtaRepository.get(applicationContext)
        val target: Class<*> = when {
            !repo.store.hasAcceptedAgreement() -> AgreementActivity::class.java
            repo.store.getProfile() == null -> EyePickActivity::class.java
            BuildConfig.IS_CAR -> CarDashboardActivity::class.java
            else -> PhoneDashboardActivity::class.java
        }
        startActivity(Intent(this, target))
        finish()
        overridePendingTransition(0, 0)
    }
}
