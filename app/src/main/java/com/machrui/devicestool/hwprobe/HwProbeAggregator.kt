package com.machrui.devicestool.hwprobe

/**
 * 探测结果的聚合（纯函数）：原始 shell 结果 → 每条探测的结论 → 报告。
 *
 * ## 降级链
 *
 * | 字段 | 依次尝试 | 全都取不到时 |
 * |---|---|---|
 * | RAM 厂商 / 代码 | `/proc/mv`（cat → sh -c cat → dd → od -c） | 写明原因（节点不存在 / 存在但 read 返回 ENOENT / 无 root / 内容无法解析） |
 * | RAM 容量 | `/proc/mv` 的 D: 行 → `/proc/meminfo` 的 MemTotal | 同上 |
 * | ROM 厂商代码 | `/proc/mv` 的 U: 行 | 写明原因；有 sysfs vendor 时标「该来源不提供此字段」 |
 * | ROM 厂商名 | 代码映射表 →（代码不在表里时）型号前缀推断 → sysfs `vendor` → SCSI INQUIRY 厂商字段 | 同上 |
 * | ROM 容量 | U: 行 → `/sys/block/sda/size`（扇区×512）→ `blockdev --getsize64` | 同上 |
 * | ROM 型号 | U: 行 → sysfs `model` → INQUIRY 产品字段 | 同上 |
 * | ROM 固件 | U: 行 → sysfs `rev` → sysfs `fwrev` → INQUIRY 修订字段 | 同上 |
 *
 * mmc 节点（`/sys/class/mmc_host/` 下的 `mmcN/mmcN:NNNN`，通配）与 `/proc/emmc` **只记录原文**，不并入 ROM 字段：
 * 分不清那是板载 eMMC 还是外插的 TF 卡。
 */
object HwProbeAggregator {

    /** 一次尝试的结论。 */
    fun classify(result: HwShellResult, exists: Boolean?, domainAvailable: Boolean): HwProbeStatus {
        if (!domainAvailable) return HwProbeStatus.NoRoot
        if (result.launchError != null) return HwProbeStatus.LaunchFailed
        if (result.timedOut) return HwProbeStatus.Timeout
        if (exists == false) return HwProbeStatus.Missing
        if (result.exitCode == 0) {
            return if (result.stdout.isNotBlank()) HwProbeStatus.Ok else HwProbeStatus.Empty
        }
        val enoent = result.stderr.contains("No such file or directory") || result.stderr.contains("ENOENT")
        return when {
            // 节点明明在（ls 看到了），read 却说 ENOENT：/proc/mv 在应用内 su 域就是这个表现
            enoent && exists == true -> HwProbeStatus.ReadEnoent
            enoent -> HwProbeStatus.Missing
            else -> HwProbeStatus.ReadFailed
        }
    }

    /**
     * 节点是否存在：看 [HwProbeSpec.existsFrom] 指向的那条 ls。
     *
     * 优先用同一个执行域的 ls 结果；那个域没跑过这条 ls 时退而求其次用别的域的（同一个文件系统，
     * 目录结构不会因执行域不同而变）。ls 本身起不来 / 超时 → null（没法判定）。
     */
    fun resolveExists(
        spec: HwProbeSpec,
        byId: Map<String, HwProbeSpec>,
        results: Map<Pair<HwProbeDomain, String>, HwShellResult>,
        domain: HwProbeDomain,
    ): Boolean? {
        val fromId = spec.existsFrom ?: return null
        val from = byId[fromId] ?: return null
        val ls = results[domain to fromId]
            ?: results.entries.firstOrNull { it.key.second == fromId }?.value
            ?: return null
        if (ls.launchError != null || ls.timedOut) return null
        if (ls.exitCode != 0 || ls.stdout.isBlank()) return false
        if (from.path == spec.path) return true
        val name = spec.path.substringAfterLast('/')
        return parseLsNames(ls.stdout).contains(name)
    }

    /** `ls -l` 的输出 → 属性名列表（符号链接取 `->` 前面那一段；目录头 / total 行不算）。 */
    fun parseLsNames(output: String): List<String> = output.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("total ") }
        .filterNot { it.endsWith(":") && it.startsWith("/") }
        .mapNotNull { line ->
            val head = if (line.contains(" -> ")) line.substringBefore(" -> ") else line
            val name = head.substringAfterLast(' ').trim()
            name.takeIf { it.isNotEmpty() && it != "." && it != ".." }
        }
        .distinct()
        .toList()

    /** 原始结果 → 每条探测跨执行域的汇总（没有可用执行域时每条探测只留一条「无 root」）。 */
    fun buildOutcomes(
        specs: List<HwProbeSpec>,
        results: Map<Pair<HwProbeDomain, String>, HwShellResult>,
        available: List<HwProbeDomain>,
    ): List<HwProbeOutcome> {
        val byId = specs.associateBy { it.id }
        return specs.filter { it.role != HwProbeRole.RootCheck }.mapNotNull { spec ->
            if (available.isEmpty()) {
                val attempt = HwProbeAttempt(spec, HwProbeDomain.None, HwShellResult(), null, HwProbeStatus.NoRoot)
                HwProbeOutcome(spec, listOf(attempt), HwProbeStatus.NoRoot, null)
            } else {
                val attempts = available.mapNotNull { domain ->
                    val raw = results[domain to spec.id] ?: return@mapNotNull null
                    val exists = resolveExists(spec, byId, results, domain)
                    val status = classify(raw, exists, true)
                    // dmesg 整段内核日志不进报告：只留按关键字过滤 + 脱敏后的行（结论仍按原始结果判）
                    val result = if (spec.id == HwProbePlan.DMESG_ID && raw.stdout.isNotEmpty()) {
                        raw.copy(stdout = HwDmesg.filter(raw.stdout).joinToString("\n"))
                    } else {
                        raw
                    }
                    HwProbeAttempt(spec, domain, result, exists, status, noteFor(spec, result, status))
                }
                // 一个域都没跑过的探测（/proc/mv 读到了就不再试后面的读法）不进明细
                if (attempts.isEmpty()) return@mapNotNull null
                val status = attempts.firstOrNull { it.status == HwProbeStatus.Ok }?.status
                    ?: attempts.first().status
                val exists = attempts.firstNotNullOfOrNull { it.exists }
                HwProbeOutcome(spec, attempts, status, exists)
            }
        }
    }

    /** 一条尝试的备注（诊断与页面都会展示）。 */
    private fun noteFor(spec: HwProbeSpec, result: HwShellResult, status: HwProbeStatus): String = when {
        spec.id == HwProbePlan.DMESG_ID && status == HwProbeStatus.Ok ->
            if (result.stdout.isBlank()) {
                "dmesg 已按关键字 dram / ddr / memory 过滤，无匹配行"
            } else {
                "dmesg 已按关键字 dram / ddr / memory 过滤（最多 " + HwDmesg.MAX_LINES + " 行），IPv4 / MAC 已打码"
            }

        spec.id == HwProbePlan.MMC_HOST_LS_ID && status == HwProbeStatus.Missing -> "该机型无 mmc_host"
        spec.id == HwProbePlan.MMC_HOST_LS_ID &&
            (status == HwProbeStatus.Empty || (status == HwProbeStatus.Ok && parseLsNames(result.stdout).isEmpty())) ->
            "该机型无 mmc 主机（/sys/class/mmc_host 为空）"

        spec.id == HwProbePlan.MMC_HOST_LS_ID && status != HwProbeStatus.Ok -> "mmc_host 状态未知，未继续探测 mmc 属性"
        else -> ""
    }

    /** 汇总成报告。 */
    fun aggregate(
        domains: List<HwDomainStatus>,
        domainChecks: List<HwProbeAttempt>,
        outcomes: List<HwProbeOutcome>,
    ): HwProbeReport {
        val byId = outcomes.associateBy { it.spec.id }
        fun outcome(id: String): HwProbeOutcome? = byId[id]
        fun winner(id: String): HwProbeAttempt? = byId[id]?.winner

        // —— /proc/mv：四种读法按固定顺序取第一个读到内容的 ——
        val procMv = HwProbePlan.PROC_MV_READ_IDS.mapNotNull { winner(it) }.firstOrNull()
        val parsed = procMv?.let { HwProbeText.parse(it.stdout) } ?: HwTextParseResult.EMPTY
        val procMvSource = procMv?.let { sourceLabel(it) }
        val procMvFailure = procMvFailure(outcomes, procMv != null)

        // —— RAM ——
        val dram = parsed.dram
        val ramVendor = vendorFrom(HwVendorKind.Dram, dram, procMvSource, procMvFailure)
        val meminfo = outcome(HwProbePlan.MEMINFO_ID)
        val memKiB = meminfo?.winner?.let { HwCapacity.parseMemTotalKiB(it.stdout) }
        val memBytes = memKiB?.let { HwCapacity.bytesFromKiB(it) }
        val ramCapacity: HwField<HwCapacityInfo> = when {
            dram?.capacityGb != null && procMvSource != null ->
                HwField(HwCapacityInfo(null, dram.capacityGb, procMvSource, HwCapacityKind.Text), procMvSource)

            memBytes != null ->
                HwField(HwCapacityInfo(memBytes, null, "/proc/meminfo（MemTotal）", HwCapacityKind.MemTotal), "/proc/meminfo（MemTotal）")

            meminfo?.winner != null ->
                failureField(listOfNotNull(meminfo), HwMissingReason.ParseFailed, "MemTotal 行无法解析")

            else -> failureField(listOfNotNull(meminfo))
        }

        // —— ROM ——
        val ufs = parsed.ufs
        val inquiryOutcome = outcome(HwProbePlan.SDA_INQUIRY_ID)
        val inquiry = inquiryOutcome?.winner?.let { HwInquiry.parseOdBytes(it.stdout) }
        val inquirySource = "/sys/block/sda/device/inquiry（SCSI INQUIRY 偏移 8/16/32）"
        val vendorOutcome = outcome(HwProbePlan.SDA_VENDOR_ID)
        val modelOutcome = outcome(HwProbePlan.SDA_MODEL_ID)
        val revOutcome = outcome(HwProbePlan.SDA_REV_ID)
        val fwrevOutcome = outcome(HwProbePlan.SDA_FWREV_ID)
        val sizeOutcome = outcome(HwProbePlan.SDA_SIZE_ID)
        val blockOutcome = outcome(HwProbePlan.BLOCKDEV_ID)

        // sysfs / INQUIRY 只给厂商名、不给代码：有名字时厂商代码的缺失原因写「该来源不提供此字段」
        val sysfsVendorKnown = vendorOutcome?.winner != null || inquiry?.vendor?.isNotEmpty() == true
        val romVendorFailure = if (sysfsVendorKnown) {
            Failure(HwMissingReason.NotProvided, "sysfs / INQUIRY 只给厂商名，不提供厂商代码")
        } else {
            procMvFailure
        }
        val romVendor = vendorFrom(HwVendorKind.Ufs, ufs, procMvSource, romVendorFailure)

        val vendorText = firstAvailable(
            fields = listOf(
                textField(vendorOutcome),
                inquiryVendor(inquiry, inquirySource),
            ),
            candidates = listOfNotNull(vendorOutcome, inquiryOutcome),
        )
        val model = firstAvailable(
            fields = listOf(
                textEntryField(ufs?.model, procMvSource),
                textField(modelOutcome),
                inquiryModel(inquiry, inquirySource),
            ),
            candidates = listOfNotNull(modelOutcome, inquiryOutcome),
        )
        val firmware = firstAvailable(
            fields = listOf(
                textEntryField(ufs?.firmware, procMvSource),
                textField(revOutcome),
                textField(fwrevOutcome),
                inquiryRevision(inquiry, inquirySource),
            ),
            candidates = listOfNotNull(revOutcome, fwrevOutcome, inquiryOutcome),
        )

        val sectors = sizeOutcome?.winner?.let { HwCapacity.parseSectors(it.stdout) }
        val sectorBytes = sectors?.let { HwCapacity.bytesFromSectors(it) }
        val blockBytes = blockOutcome?.winner?.let { HwCapacity.parseBlockdevBytes(it.stdout) }
        // 块设备的实际字节数：与 U: 行的标称值互不干扰，页面与诊断里两种都摆出来
        val blockCapacity: HwField<HwCapacityInfo> = when {
            sectorBytes != null ->
                HwField(HwCapacityInfo(sectorBytes, null, "/sys/block/sda/size（扇区数×512）", HwCapacityKind.Sectors), "/sys/block/sda/size（扇区数×512）")

            blockBytes != null ->
                HwField(HwCapacityInfo(blockBytes, null, "blockdev --getsize64 /dev/block/sda", HwCapacityKind.Blockdev), "blockdev --getsize64 /dev/block/sda")

            sizeOutcome?.winner != null || blockOutcome?.winner != null ->
                failureField(listOfNotNull(sizeOutcome, blockOutcome), HwMissingReason.ParseFailed, "容量数值无法解析")

            else -> failureField(listOfNotNull(sizeOutcome, blockOutcome))
        }
        // 主容量：U: 行给的标称 GB 优先；没有 U: 行时就是块设备的实际字节数
        val romCapacity: HwField<HwCapacityInfo> = if (ufs?.capacityGb != null && procMvSource != null) {
            HwField(HwCapacityInfo(null, ufs.capacityGb, procMvSource, HwCapacityKind.Text), procMvSource)
        } else {
            blockCapacity
        }

        // —— 原始内容（可复制）与目录项 ——
        val rawTexts = mutableListOf<HwRawText>()
        for (o in outcomes) {
            val win = o.winner ?: continue
            if (o.spec.role != HwProbeRole.Read || o.spec.sensitive) continue
            // /proc/mv 的四种读法只留真正被采用的那一条
            if (o.spec.id in HwProbePlan.PROC_MV_READ_IDS && win !== procMv) continue
            val text = when (o.spec.id) {
                HwProbePlan.MEMINFO_ID -> HwCapacity.memTotalLine(win.stdout)
                HwProbePlan.DMESG_ID -> HwDmesg.filter(win.stdout).joinToString("\n")
                HwProbePlan.SDA_INQUIRY_ID -> inquiry?.let {
                    "vendor=" + it.vendor + " model=" + it.model + " rev=" + it.revision
                }.orEmpty()

                else -> win.stdout.trim()
            }
            if (text.isBlank()) continue
            rawTexts += HwRawText(sourceLabel(win), text)
        }

        val listings = outcomes.mapNotNull { o ->
            if (o.spec.role != HwProbeRole.List || !o.spec.directory) return@mapNotNull null
            val win = o.winner ?: return@mapNotNull null
            HwDirListing(o.spec.path, parseLsNames(win.stdout))
        }

        return HwProbeReport(
            domains = domains,
            ram = HwRamInfo(vendor = ramVendor, capacity = ramCapacity),
            rom = HwRomInfo(
                vendor = romVendor,
                vendorText = vendorText,
                capacity = romCapacity,
                blockCapacity = blockCapacity,
                model = model,
                firmware = firmware,
                serialPresent = outcome(HwProbePlan.SDA_SERIAL_ID)?.winner != null,
            ),
            outcomes = outcomes,
            domainChecks = domainChecks,
            listings = listings,
            rawTexts = rawTexts,
        )
    }

    /** 字段来源的写法：节点（读法 · 执行域）。 */
    fun sourceLabel(attempt: HwProbeAttempt): String {
        val filtered = if (attempt.id == HwProbePlan.DMESG_ID) " · 已按关键字过滤" else ""
        return attempt.path + "（" + attempt.method.label + " · " + attempt.domain.label + filtered + "）"
    }

    // ———— 内部工具 ————

    private data class Failure(val reason: HwMissingReason, val detail: String)

    private fun vendorFrom(
        kind: HwVendorKind,
        entry: HwTextEntry?,
        source: String?,
        failure: Failure,
    ): HwVendor {
        if (entry == null || source == null) {
            return HwVendor(null, null, null, null, failure.reason, failure.detail)
        }
        val raw = entry.rawCode
            ?: return HwVendor(null, null, null, source, HwMissingReason.ParseFailed, "D:/U: 行里没有厂商代码")
        val code = entry.code
            ?: return HwVendor(raw, null, null, source, HwMissingReason.ParseFailed, "厂商代码不是 0x 十六进制：" + raw)
        // 代码表优先；表外的代码才按型号前缀推断（DRAM 的 D: 行没有型号，entry.model 恒为 null）
        val resolved = HwVendorCodes.resolve(kind, code, raw, entry.model)
        return HwVendor(raw, code, resolved.name, source, null, resolved.note, resolved.basis)
    }

    /** /proc/mv 读不到（或读到了但没有 D:/U: 行）时的原因。 */
    private fun procMvFailure(outcomes: List<HwProbeOutcome>, readSomething: Boolean): Failure {
        val reads = outcomes.filter { it.spec.id in HwProbePlan.PROC_MV_READ_IDS }
        if (reads.isEmpty() || reads.all { it.status == HwProbeStatus.NoRoot }) {
            return Failure(HwMissingReason.NoRoot, "没有可用的执行域（无 root / 无 shell 通道）")
        }
        if (readSomething) return Failure(HwMissingReason.ParseFailed, "读到的内容里没有 D: / U: 行")

        val ls = outcomes.firstOrNull { it.spec.id == HwProbePlan.PROC_MV_LS_ID }
        if (ls != null && ls.status != HwProbeStatus.Ok && ls.status != HwProbeStatus.Empty) {
            // ls 自己就失败了：它能直接定性（不存在 / 超时 / 起不来 / 无执行域）
            return Failure(ls.status.toMissingReason(), ls.failureText)
        }
        val statuses = reads.map { it.status }
        val reason = when {
            statuses.any { it == HwProbeStatus.Timeout } -> HwMissingReason.Timeout
            statuses.all { it == HwProbeStatus.ReadEnoent } -> HwMissingReason.ReadEnoent
            statuses.any { it == HwProbeStatus.ReadFailed } -> HwMissingReason.ReadFailed
            statuses.any { it == HwProbeStatus.LaunchFailed } -> HwMissingReason.LaunchFailed
            else -> statuses.firstOrNull()?.toMissingReason() ?: HwMissingReason.NodeMissing
        }
        val detail = reads.joinToString("；") { it.spec.method.label + " → " + it.failureText }
        return Failure(reason, detail)
    }

    /** 一条「读文本」的探测 → 字段（值去掉首尾空白）。 */
    private fun textField(outcome: HwProbeOutcome?): HwField<String>? {
        if (outcome == null) return null
        val win = outcome.winner ?: return failureField(listOf(outcome))
        val value = win.stdout.trim()
        return if (value.isEmpty()) {
            HwField(null, outcome.spec.path, HwMissingReason.Empty, "")
        } else {
            HwField(value, outcome.spec.path)
        }
    }

    private fun textEntryField(value: String?, source: String?): HwField<String>? =
        if (value != null && source != null) HwField(value, source) else null

    private fun inquiryVendor(inquiry: HwInquiry.Fields?, source: String): HwField<String>? =
        inquiry?.vendor?.takeIf { it.isNotEmpty() }?.let { HwField(it, source) }

    private fun inquiryModel(inquiry: HwInquiry.Fields?, source: String): HwField<String>? =
        inquiry?.model?.takeIf { it.isNotEmpty() }?.let { HwField(it, source) }

    private fun inquiryRevision(inquiry: HwInquiry.Fields?, source: String): HwField<String>? =
        inquiry?.revision?.takeIf { it.isNotEmpty() }?.let { HwField(it, source) }

    /** 按顺序取第一个有值的候选；全都没有时用候选探测的失败原文合成一条缺失原因。 */
    private fun <T> firstAvailable(fields: List<HwField<T>?>, candidates: List<HwProbeOutcome>): HwField<T> {
        val hit = fields.filterNotNull().firstOrNull { it.value != null }
        if (hit != null) return hit
        if (candidates.isEmpty()) return HwField(null, null, HwMissingReason.NodeMissing, "")
        if (candidates.all { it.winner != null }) {
            return HwField(null, null, HwMissingReason.ParseFailed, "读到了内容但解析不出字段")
        }
        return failureField(candidates)
    }

    private fun failureField(
        candidates: List<HwProbeOutcome>,
        overrideReason: HwMissingReason? = null,
        overrideDetail: String? = null,
    ): HwField<Nothing> {
        if (candidates.isEmpty()) return HwField(null, null, HwMissingReason.NodeMissing, "")
        val reason = overrideReason ?: candidates.first().status.toMissingReason()
        val detail = overrideDetail ?: candidates.joinToString("；") { shortName(it) + "：" + it.failureText }
        return HwField(null, null, reason, detail)
    }

    private fun shortName(outcome: HwProbeOutcome): String =
        outcome.spec.path.substringAfterLast('/').ifEmpty { outcome.spec.path }
}
