package com.machrui.devicestool.temproot.payload

import com.machrui.devicestool.temproot.DeviceFacts

/**
 * 载荷匹配：把「设备事实」和「载荷索引」合成一个**带原因的结论**
 * （纯函数，单测见 `PayloadMatcherTest`）。
 *
 * 判据三层，顺序固定 —— 后一层只在前一层有候选时才判，所以「为什么没配上」永远只有
 * 一个确定答案，不会出现「既说 ABI 不符又说内核不符」：
 *
 *  1. **ABI**：设备主 ABI vs 载荷 ABI（`arm64-v8a` ≈ `arm64`）；
 *  2. **机型**：`ro.product.device` vs 载荷 `device` 段（大小写不敏感、归一化后比较，`any` 通配）；
 *  3. **内核**：`uname -r` vs 载荷 `kernelHint` 段（见 [PayloadKernelHint]）。
 *
 * 三层都过之后，若有多条命中，**优先选内核提示更具体的那条**（`6657` 优于 `any`）——
 * 与「越精确越优先」的直觉一致，也让同一个机型有多条载荷时行为是确定的。
 */
sealed interface PayloadMatch {

    /** 命中：[candidates] 是同样命中的条数（>1 表示有多份可选，页面可提示）。 */
    data class Matched(val entry: PayloadEntry, val candidates: Int = 1) : PayloadMatch

    /** 载荷库里有能跑该 ABI 的，但没有一条登记了这个机型。 */
    data class DeviceMismatch(val expected: List<String>, val actual: String) : PayloadMatch

    /** 机型对上了，但内核都不在提示范围内。 */
    data class KernelMismatch(
        val expected: List<String>,
        val actual: String,
        val devices: List<String> = emptyList(),
    ) : PayloadMatch

    /** 载荷库里的 ABI 与设备不一致（例如都是 arm64，设备却是 x86_64）。 */
    data class AbiMismatch(val expected: List<String>, val actual: String) : PayloadMatch

    /** 载荷库是空的 —— 一条都没导入。 */
    data object NoPayload : PayloadMatch

    /** 稳定代号（日志 / 详情用；不参与 UI 文案映射）。 */
    val code: String
        get() = when (this) {
            is Matched -> "Matched"
            is DeviceMismatch -> "DeviceMismatch"
            is KernelMismatch -> "KernelMismatch"
            is AbiMismatch -> "AbiMismatch"
            NoPayload -> "NoPayload"
        }

    /** 命中的载荷（只有 [Matched] 有；其余一律 null，便于「没配上就别跑」的写法）。 */
    val entryOrNull: PayloadEntry?
        get() = (this as? Matched)?.entry

    /** 是否命中。 */
    val isMatched: Boolean get() = this is Matched
}

/** 匹配器（无状态）。 */
object PayloadMatcher {

    /** 用整份设备事实匹配。 */
    fun match(index: PayloadIndex, facts: DeviceFacts): PayloadMatch =
        match(
            index = index,
            kernelRelease = facts.kernelRelease,
            productDevice = facts.productDevice,
            abi = facts.abi,
        )

    /** 只给三个键的匹配入口（单测 / 截图不必造整个 [DeviceFacts]）。 */
    fun match(
        index: PayloadIndex,
        kernelRelease: String,
        productDevice: String,
        abi: String,
    ): PayloadMatch {
        if (index.isEmpty) return PayloadMatch.NoPayload

        val abiOk = index.entries.filter { PayloadAbi.accepts(abi, it.abi) }
        if (abiOk.isEmpty()) {
            return PayloadMatch.AbiMismatch(expected = index.abis(), actual = abi.ifBlank { "—" })
        }

        val deviceOk = abiOk.filter { PayloadName.deviceMatches(it.device, productDevice) }
        if (deviceOk.isEmpty()) {
            return PayloadMatch.DeviceMismatch(
                expected = abiOk.map { it.device }.distinct(),
                actual = productDevice.ifBlank { "—" },
            )
        }

        val kernelOk = deviceOk.filter { entry ->
            val hint = PayloadKernelHint.parse(entry.kernelHint)
            hint != null && hint.matches(kernelRelease)
        }
        if (kernelOk.isEmpty()) {
            return PayloadMatch.KernelMismatch(
                expected = deviceOk.map { it.kernelHint }.distinct(),
                actual = kernelRelease.ifBlank { "—" },
                devices = deviceOk.map { it.device }.distinct(),
            )
        }

        val best = kernelOk.sortedWith(
            compareBy({ if (it.kernelHint.equals(PayloadName.WILDCARD, ignoreCase = true)) 1 else 0 }, { it.id }),
        ).first()
        return PayloadMatch.Matched(entry = best, candidates = kernelOk.size)
    }
}
