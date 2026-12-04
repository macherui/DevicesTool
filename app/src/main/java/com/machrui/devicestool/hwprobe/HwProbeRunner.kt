package com.machrui.devicestool.hwprobe

/**
 * 探测执行器：按 [HwProbePlan] 的顺序逐条跑命令，每条按执行域优先级逐域尝试。
 *
 * ## 跨域降级规则
 *
 * 一条命令先在第一个可用执行域里跑：
 *  - 读到了内容（[HwProbeStatus.Ok]）、内容为空（[HwProbeStatus.Empty]）、节点不存在
 *    （[HwProbeStatus.Missing]）—— 这三种结论**到此为止**（同一个文件系统，别的域不会更对）；
 *  - 其余失败（存在但 read 返回 ENOENT / 读取失败 / 超时 / 起不来）—— 落到下一个可用执行域，
 *    每个域的失败原文都记进探测明细。
 *
 * `/proc/mv` 的四种读法（cat → sh -c cat → dd → od -c）按顺序试，**有一种读到了就不再试后面的**
 * （失败原文已经逐条记下）；每种读法内部仍然逐域降级。
 *
 * `/sys/class/mmc_host` 不存在（或为空）的机型**不再逐个试 mmc 通配属性**：只留一条目录探测，
 * 备注里写明「该机型无 mmc_host」。
 *
 * 没有任何可用执行域时**一条命令都不跑**（否则未授权的 su 会一条条卡到超时），
 * 每条探测直接记「无 root」。
 */
object HwProbeRunner {

    fun run(
        domains: List<HwProbeShell>,
        plan: List<HwProbeSpec> = HwProbePlan.specs,
    ): HwProbeReport {
        val shells = domains.associateBy { it.domain }
        val results = LinkedHashMap<Pair<HwProbeDomain, String>, HwShellResult>()
        val statuses = mutableListOf<HwDomainStatus>()
        val checks = mutableListOf<HwProbeAttempt>()
        val rootSpec = plan.first { it.role == HwProbeRole.RootCheck }

        for (shell in domains) {
            val preflight = runCatching { shell.preflight() }.getOrNull()
            val result = if (preflight != null) {
                HwShellResult(launchError = preflight)
            } else {
                safeExec(shell, rootSpec.command)
            }
            results[shell.domain to rootSpec.id] = result
            val uid = result.stdout.trim()
            val available = preflight == null &&
                result.exitCode == 0 &&
                uid.isNotEmpty() &&
                uid.all { it.isDigit() }
            val detail = if (available) {
                "uid=" + uid
            } else {
                preflight
                    ?: HwProbeAttempt(rootSpec, shell.domain, result, null, HwProbeAggregator.classify(result, null, true)).errorText
            }
            statuses += HwDomainStatus(shell.domain, available, if (available) uid else "", detail)
            checks += HwProbeAttempt(
                spec = rootSpec,
                domain = shell.domain,
                result = result,
                exists = null,
                status = HwProbeAggregator.classify(result, null, true),
            )
        }

        val available = statuses.filter { it.available }.map { it.domain }
        val byId = plan.associateBy { it.id }

        /** 跑一条探测：逐域降级，返回最后一次尝试的结论。 */
        fun probe(spec: HwProbeSpec): HwProbeStatus {
            var last = HwProbeStatus.NoRoot
            for (domain in available) {
                val shell = shells[domain] ?: continue
                val result = safeExec(shell, spec.command)
                results[domain to spec.id] = result
                val exists = HwProbeAggregator.resolveExists(spec, byId, results, domain)
                val status = HwProbeAggregator.classify(result, exists, true)
                last = status
                if (status == HwProbeStatus.Ok || status == HwProbeStatus.Empty || status == HwProbeStatus.Missing) {
                    return status
                }
            }
            return last
        }

        if (available.isNotEmpty()) {
            var procMvRead = false
            var mmcHostAbsent = false
            for (spec in plan) {
                if (spec.role == HwProbeRole.RootCheck) continue
                val isProcMvRead = spec.id in HwProbePlan.PROC_MV_READ_IDS
                if (isProcMvRead && procMvRead) continue
                // /sys/class/mmc_host 不存在（或为空）时不去逐个试 mmc 通配，少几行「No such file」
                if (mmcHostAbsent && spec.id in HwProbePlan.MMC_IDS) continue
                if (probe(spec) == HwProbeStatus.Ok && isProcMvRead) procMvRead = true
                if (spec.id == HwProbePlan.MMC_HOST_LS_ID) {
                    val listings = available.mapNotNull { results[it to spec.id] }
                    mmcHostAbsent = listings.none {
                        it.exitCode == 0 && HwProbeAggregator.parseLsNames(it.stdout).isNotEmpty()
                    }
                }
            }
        }

        val outcomes = HwProbeAggregator.buildOutcomes(plan, results, available)
        return HwProbeAggregator.aggregate(statuses, checks, outcomes)
    }

    /** 起进程 / 跑命令本身抛异常时不让整次探测挂掉：记成「命令无法执行」。 */
    private fun safeExec(shell: HwProbeShell, command: String): HwShellResult = try {
        shell.exec(command, HwProbePlan.TIMEOUT_MS)
    } catch (t: Throwable) {
        HwShellResult(launchError = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName)
    }
}
