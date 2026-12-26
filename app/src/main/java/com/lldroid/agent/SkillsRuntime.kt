package com.lldroid.agent

import android.content.Context
import java.io.File

/** Ленивая инициализация локального хранилища скиллов для агента и UI. */
object SkillsRuntime {
    @Volatile
    private var repositoryRef: SkillsRepository? = null

    fun init(context: Context) {
        if (repositoryRef != null) return
        synchronized(this) {
            if (repositoryRef == null) {
                val dir = File(context.applicationContext.filesDir, "skills")
                repositoryRef = SkillsRepository(FileSkillStorage(dir))
            }
        }
    }

    fun repository(): SkillsRepository? = repositoryRef

    fun ensure(context: Context): SkillsRepository {
        init(context)
        return repositoryRef ?: SkillsRepository(FileSkillStorage(File(context.filesDir, "skills")))
    }
}
