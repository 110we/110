package com.crawler.domain.engine

import com.crawler.domain.model.ExtractedData

/**
 * 爬取结果的落地接口。引擎每处理完一个 URL（成功或失败）就调用一次，
 * 由上层决定如何持久化，使引擎本身不依赖数据库，便于单元测试。
 */
interface ResultSink {
    suspend fun save(taskId: String, result: ExtractedData)
}
