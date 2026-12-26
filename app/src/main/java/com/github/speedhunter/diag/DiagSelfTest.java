package com.github.speedhunter.diag;

import java.util.List;

/**
 * 诊断协议内核自检：纯逻辑、无硬件/无传输依赖，用来在「车辆诊断」页证明离线内核可用，
 * 并作为后续接入真实传输层（VCI 硬件 BLE/SPP 或原厂 App 通道）前的回归基准。
 *
 * <p>移植自 obd-diag/ZeehoDiag 的 ProtocolTest 覆盖项：ISO-TP 往返、
 * UDS 等级 1 已知向量、RS485 帧、DTC 解码、UDS 应答解析。</p>
 */
public final class DiagSelfTest {
    private DiagSelfTest() {}

    public static String run() {
        StringBuilder sb = new StringBuilder();
        sb.append("诊断协议内核自检  (obd-diag 离线核心 v0.1)\n");
        sb.append("========================================\n");
        int pass = 0, fail = 0;

        // 1) ISO-TP 多帧往返
        try {
            byte[] payload = new byte[20];
            for (int i = 0; i < payload.length; i++) payload[i] = (byte) i;
            List<byte[]> frames = IsoTp.encode(payload, (byte) 0x00);
            byte[] back = IsoTp.decode(frames);
            if (java.util.Arrays.equals(payload, back)) {
                sb.append("[PASS] ISO-TP 多帧往返：20 字节 → ").append(frames.size()).append(" 帧 → 还原\n");
                pass++;
            } else { sb.append("[FAIL] ISO-TP 多帧往返：还原不一致\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] ISO-TP: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 2) UDS 等级 1 seed-key 已知向量
        try {
            int key = Uds.keyLevel1(0x00000000);
            if (key == 0x8036194E) {
                sb.append(String.format("[PASS] UDS L1 seed-key：seed=0 → key=0x%08X\n", key));
                pass++;
            } else {
                sb.append(String.format("[FAIL] UDS L1 seed-key：期望 0x8036194E 实得 0x%08X\n", key));
                fail++;
            }
        } catch (Throwable t) {
            sb.append("[FAIL] UDS L1: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 3) RS485 CF/ED 帧往返
        try {
            byte[] payload = Hex.parse("01 02 03 A5");
            byte[] frame = Rs485.encode(0x59, payload);
            Rs485.Frame back = Rs485.decode(frame);
            if (back.node == 0x59 && java.util.Arrays.equals(back.payload, payload)) {
                sb.append("[PASS] RS485 帧：node=0x59 len=4 往返一致\n");
                pass++;
            } else { sb.append("[FAIL] RS485 帧：往返不一致\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] RS485: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 4) DTC 解码
        try {
            byte[] resp = Hex.parse("59 02 09 01 23 45 19 06 78 90 24");
            List<DtcCodec.DecodedDtc> dtcs = DtcCodec.decode(resp);
            if (dtcs.size() == 2
                    && "012345".equals(dtcs.get(0).code)
                    && "067890".equals(dtcs.get(1).code)) {
                sb.append("[PASS] DTC 解码：2 条 → ").append(dtcs.get(0)).append(", ").append(dtcs.get(1)).append('\n');
                pass++;
            } else { sb.append("[FAIL] DTC 解码：期望 2 条\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] DTC: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 5) UDS 应答解析（正/负响应）
        try {
            Uds.Response pos = Uds.parseResponse(0x22, Hex.parse("62 F190 563358"));
            Uds.Response neg = Uds.parseResponse(0x22, Hex.parse("7F 22 78"));
            if (pos.positive && pos.data.length == 5
                    && !neg.positive && neg.code == 0x78) {
                sb.append("[PASS] UDS 应答解析：正响应 DID 数据 3 字节 / 负响应 NRC=0x78(pending)\n");
                pass++;
            } else { sb.append("[FAIL] UDS 应答解析：语义不符\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] UDS parse: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 6) EOL 认证帧向量(2026-11-06 实抓逐字节 + ×2023 数学复核)
        try {
            byte[] a1 = ZeehoRs485Ops.EOL_AUTH_1;
            byte[] a2 = ZeehoRs485Ops.EOL_AUTH_2;
            boolean vec = Hex.format(a1).replace(" ", "").equalsIgnoreCase("4346F40901E33A2D47D5576C769D4544")
                    && Hex.format(a2).replace(" ", "").equalsIgnoreCase("4346F40902AFC04B0FE9A69FDFD54544");
            boolean math = ZeehoRs485Ops.eolProof(0x472D3AE3) == 0x766C57D5
                    && ZeehoRs485Ops.eolProof(0x0F4BC0AF) == (int) 0xDF9FA6E9L
                    && ZeehoRs485Ops.eolProof(0) == 0;
            if (vec && math) {
                sb.append("[PASS] EOL 认证：两帧常量=实抓,×2023 公式双向量+零向量复核\n");
                pass++;
            } else { sb.append("[FAIL] EOL 认证向量/公式\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] EOL 认证: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 7) NFC 学卡/删卡帧(EOL 0x39/0x3A)与序列
        try {
            byte[] on = ZeehoRs485Ops.nfcLearnSwitch(0);
            byte[] del = ZeehoRs485Ops.nfcDelete(0);
            List<byte[]> study = ZeehoRs485Ops.nfcStudySequence(0);
            List<byte[]> delSeq = ZeehoRs485Ops.nfcDeleteSequence();
            boolean ok = Hex.format(on).replace(" ", "").equalsIgnoreCase("4346F4023900 2F4544".replace(" ", ""))
                    && Hex.format(del).replace(" ", "").equalsIgnoreCase("4346F4023A00304544")
                    && study.size() == 2 && delSeq.size() == 3;
            if (ok) {
                sb.append("[PASS] NFC 帧：学习开关(3900)/删卡(3A00);删卡请求序列=认证两帧+删卡，不含主从握手\n");
                pass++;
            } else { sb.append("[FAIL] NFC 帧不符\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] NFC 帧: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 8) VciLink L3 解析（真实抓包流片段）
        try {
            byte[] stream = Hex.parse("56 00 05 00 17 69 01 01 2D");
            List<VciLink.DataFrame> fs = VciLink.parseStream(stream);
            boolean ok = fs.size() == 1 && !fs.get(0).fromVehicle
                    && fs.get(0).cmd == VciLink.CMD_POLL
                    && Hex.format(fs.get(0).data).replace(" ", "").equalsIgnoreCase("0101");
            if (ok) {
                sb.append("[PASS] VCI L3 解析：69 轮询帧 seq/cmd/data 提取一致\n");
                pass++;
            } else { sb.append("[FAIL] VCI L3 解析不符\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] VCI L3: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 9) VciLink 从 cmd68 帧提取 CF/ED
        try {
            byte[] l3stream = Hex.parse("56 00 16 00 42 68 01 00 96"
                    + " 43 46 F4 09 01 E3 3A 2D 47 D5 57 6C 76 9D 45 44 B3");
            List<VciLink.DataFrame> fs = VciLink.parseStream(l3stream);
            List<byte[]> cfs = fs.isEmpty() ? java.util.Collections.emptyList() : VciLink.extractCfFrames(fs.get(0));
            boolean ok = cfs.size() == 1
                    && Hex.format(cfs.get(0)).replace(" ", "").equalsIgnoreCase("4346F40901E33A2D47D5576C769D4544");
            if (ok) {
                sb.append("[PASS] VCI cmd68 → CF/ED 提取：厂钥块1 完整还原\n");
                pass++;
            } else { sb.append("[FAIL] CF/ED 提取不符\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] CF提取: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 10) 里程双路线帧(RS485 DID 直写 + EOL 0x4F)
        try {
            byte[] did = ZeehoRs485Ops.mileageWriteDid(0x030324);
            byte[] eol = ZeehoRs485Ops.mileageWriteEol(0x00030201);
            String didHex = Hex.format(did).replace(" ", "");
            boolean ok2 = didHex.startsWith("434614062E030903 0324".replace(" ", "")) && didHex.endsWith("4544") && didHex.length() == 26;
            String eolHex = Hex.format(eol).replace(" ", "");
            boolean ok3 = eolHex.startsWith("4346F4064F00") && eolHex.endsWith("4544");
            if (ok2 && ok3) {
                sb.append("[PASS] 里程帧：DID 0309 大端 + EOL 0x4F 小端(社区文档 3.2.2)\n");
                pass++;
            } else { sb.append("[FAIL] 里程帧不符: ").append(didHex).append(' ').append(eolHex).append('\n'); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] 里程帧: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 11) L3 组帧 + XOR crc(对照实抓帧)
        try {
            byte[] f = VciLink.buildFrame(0x17, VciLink.CMD_POLL, Hex.parse("01 01"));
            String h = Hex.format(f).replace(" ", "");
            boolean ok = h.equalsIgnoreCase("560005001769010 12D".replace(" ", ""));
            if (ok) {
                sb.append("[PASS] L3 组帧：56/69 轮询帧与实抓逐字节一致(XOR crc)\n");
                pass++;
            } else { sb.append("[FAIL] L3 组帧: ").append(h).append('\n'); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] L3 组帧: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 12) wrapRs485ForVci + DTC 帧
        try {
            byte[] wrapped = ZeehoRs485Ops.wrapRs485ForVci(ZeehoRs485Ops.EOL_AUTH_1);
            // 期望负载: 00 seq + 68 + 010096 + CF(16B)
            byte[] expect = Hex.parse("01 00 96 43 46 F4 09 01 E3 3A 2D 47 D5 57 6C 76 9D 45 44");
            boolean okW = java.util.Arrays.equals(wrapped, expect);
            String rd = Hex.format(ZeehoRs485Ops.dtcReadEol()).replace(" ", "");
            List<byte[]> cl = ZeehoRs485Ops.dtcClearRs485Sequence();
            boolean okD = rd.startsWith("4346F4025100") && rd.endsWith("4544") && cl.size() == 5; // 认证2+写零3
            if (okW && okD) {
                sb.append("[PASS] VCI 包装(010096 前缀) + DTC 读(51)/清码序列(33/36/38 写零)\n");
                pass++;
            } else { sb.append("[FAIL] wrap/DTC: w=").append(okW).append(" d=").append(okD).append('\n'); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] wrap/DTC: ").append(t.getMessage()).append('\n'); fail++;
        }

        try {
            byte[] stream = Hex.parse("AA 55 00 0E 00 05 FF FA 00 00 02 00 00 F3 56 00 05 00 17 69 01 01 2D AA 55 00 0F 00 05 FF FA 01 00 00 01 02 F2");
            final int[] counts = new int[2];
            VciLink.StreamDecoder decoder = new VciLink.StreamDecoder();
            VciLink.StreamDecoder.Sink sink = new VciLink.StreamDecoder.Sink() {
                public void onL2(byte[] frame) { counts[0]++; }
                public void onData(VciLink.DataFrame frame) { if (frame.cmd == 0x69) counts[1]++; }
            };
            for (byte b : stream) decoder.accept(new byte[]{b}, 1, sink);
            if (counts[0] == 2 && counts[1] == 1) {
                sb.append("[PASS] VCI 混合流逐字节拆包与粘包\n"); pass++;
            } else { sb.append("[FAIL] VCI 混合流计数\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] VCI 混合流: ").append(t.getMessage()).append('\n'); fail++;
        }
        // 13) 官方主从切换帧 + ABS fff7 key 解析(2026-11-10 官方抓取向量)
        try {
            String exp89 = "4346894015000000000020000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000FE4544";
            boolean ok89 = Hex.format(ZeehoRs485Ops.MASTER_SLAVE_89).replace(" ", "").equalsIgnoreCase(exp89);
            boolean ok71 = Hex.format(ZeehoRs485Ops.MASTER_SLAVE_CONFIRM_71).replace(" ", "")
                    .equalsIgnoreCase("4346714000000000000020000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000D14544")
                    && Hex.format(ZeehoRs485Ops.MASTER_SLAVE_EXIT_71).replace(" ", "")
                    .equalsIgnoreCase("4346714000000000000040000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000F14544");
            byte[] fff7 = Hex.parse("AA55000B0008FFF701000430A9D7932C");
            boolean okKey = java.util.Arrays.equals(ZeehoRs485Ops.parseFff7Key(fff7), Hex.parse("30A9D793"))
                    && ZeehoRs485Ops.parseFff7Key(Hex.parse("AA55000B0005FFFA0000020000F3")) == null;
            if (ok89 && ok71 && okKey) {
                sb.append("[PASS] 主从切换帧 0x89(15…20)/0x71(20/40) + fff7 key 解析 = 官方抓取向量\n");
                pass++;
            } else { sb.append("[FAIL] 主从切换/fff7 向量\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] 主从切换向量: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 14) EOL 动态两步认证(协议总汇 §3.2.1 逐字节) + UDS L1 全向量
        try {
            String a1 = Hex.format(ZeehoRs485Ops.eolAuth1Dynamic()).replace(" ", "");
            boolean okA1 = a1.equalsIgnoreCase("4346F4090101000000E7070000ED4544");
            byte[] ch = Hex.parse("E3 3A 2D 47");
            byte[] a2 = ZeehoRs485Ops.eolAuth2For(ch);
            String a2Hex = Hex.format(a2).replace(" ", "");
            boolean okA2 = a2Hex.equalsIgnoreCase("4346F40902E33A2D47D5576C769E4544");
            boolean okProof = ZeehoRs485Ops.eolProof(1) == 0x7E7
                    && ZeehoRs485Ops.eolProof(0x472D3AE3) == 0x766C57D5
                    && ZeehoRs485Ops.eolProof(0x0F4BC0AF) == (int) 0xDF9FA6E9L;
            boolean okUds = Uds.keyLevel1(0x00000000) == 0x8036194E
                    && Uds.keyLevel1(0x12345678) == 0xF0961468
                    && Uds.keyLevel1(0xFFFFFFFF) == (int) 0x7089E6B1L;
            boolean okEol = Hex.format(ZeehoRs485Ops.eolBatteryVoltage()).replace(" ", "").equalsIgnoreCase("4346F4025000 464544".replace(" ", ""))
                    && Hex.format(ZeehoRs485Ops.eolMaintMileage()).replace(" ", "").equalsIgnoreCase("4346F4023D00 334544".replace(" ", ""))
                    && Hex.format(ZeehoRs485Ops.eolStatusBitmap(0)).replace(" ", "").equalsIgnoreCase("4346F4026F00 654544".replace(" ", ""))
                    && Hex.format(ZeehoRs485Ops.eolStatusBitmap(2)).replace(" ", "").equalsIgnoreCase("4346F4026F02 674544".replace(" ", ""))
                    && ZeehoRs485Ops.DID_TABLE.length == 8;
            if (okA1 && okA2 && okProof && okUds && okEol) {
                sb.append("[PASS] EOL 动态认证(§3.2.1 帧①/帧②+×2023 向量) + UDS L1 三向量 + EOL 读族/DID 表\n");
                pass++;
            } else {
                sb.append("[FAIL] 动态认证 a1=").append(okA1).append(" a2=").append(okA2)
                        .append(" proof=").append(okProof).append(" uds=").append(okUds).append(" eol=").append(okEol).append('\n');
                fail++;
            }
        } catch (Throwable t) {
            sb.append("[FAIL] 动态认证: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 16) 官方读版本流程常量(2026-11-15 02:24 zscan 黄金抓取逐字节)
        try {
            // 逐段校验:头 + 节点 + 长度 0x40 + 载荷 + 校验和 + 尾;校验和 = (node+len+Σdata)&FF
            Rs485.Frame fr = Rs485.decode(ZeehoRs485Ops.VERSION_SCAN_89);
            boolean okFr = fr.node == 0x89 && fr.payload.length == 64
                    && (fr.payload[0] & 0xFF) == 0x2B && (fr.payload[3] & 0xFF) == 0x0C
                    && (fr.payload[20] & 0xFF) == 0xCC && (fr.payload[24] & 0xFF) == 0x0E; // 时间戳域 CC6440750E 位于 [20..24]
            String conf71 = Hex.format(ZeehoRs485Ops.VERSION_CONFIRM_71).replace(" ", "");
            Rs485.Frame fr71 = Rs485.decode(ZeehoRs485Ops.VERSION_CONFIRM_71);
            Rs485.Frame frExit = Rs485.decode(ZeehoRs485Ops.VERSION_EXIT_71);
            boolean ok71 = fr71.node == 0x71 && fr71.payload.length == 64 && (fr71.payload[6] & 0xFF) == 0x04
                    && frExit.node == 0x71 && frExit.payload.length == 64 && (frExit.payload[6] & 0xFF) == 0x40
                    && ZeehoRs485Ops.VERSION_EXIT_71 != ZeehoRs485Ops.VERSION_CONFIRM_71
                    && ZeehoRs485Ops.VERSION_SCAN_DELAY_MS == 1107;
            if (okFr && ok71) {
                sb.append("[PASS] 读版本寻址扫描 0x89(64B 黄金载荷) + 确认 0x71(04)/退出 0x71(40) 分帧 + 1107ms 节奏\n");
                pass++;
            } else {
                sb.append("[FAIL] 读版本常量 scan=").append(okFr).append(" conf71=").append(ok71).append('\n');
                fail++;
            }
        } catch (Throwable t) {
            sb.append("[FAIL] 读版本常量: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 17) CfStream 流式增量解码(BLE 透传链路核心:任意分片/粘包/夹垃圾重同步)
        try {
            byte[] f1 = Rs485.encode(0x59, Hex.parse("01 02 03 A5"));
            byte[] f2 = Rs485.encode(0xFC, Hex.parse("50 00"));
            // 拼一条「垃圾3B + f1整帧 + f2整帧」流,再切成「垃圾+f1前4字节 | 其余」,模拟 BLE 分片+噪声
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            all.write(new byte[]{(byte) 0xAA, (byte) 0xBB, (byte) 0xCC});
            all.write(f1, 0, f1.length);
            all.write(f2, 0, f2.length);
            byte[] blob = all.toByteArray();
            int split = 3 + 4; // 垃圾 + f1 前半
            CfStream st = new CfStream();
            List<byte[]> out1 = st.feed(java.util.Arrays.copyOf(blob, split), split); // 垃圾+半帧 → 无完整帧
            List<byte[]> out2 = st.feed(java.util.Arrays.copyOfRange(blob, split, blob.length), blob.length - split); // 补完 f1 + 整帧 f2
            boolean ok = out1.isEmpty() && out2.size() == 2
                    && java.util.Arrays.equals(out2.get(0), f1)
                    && java.util.Arrays.equals(out2.get(1), f2);
            if (ok) {
                sb.append("[PASS] CfStream 流式解码：垃圾重同步 + 跨块半帧拼接,2 帧完整还原\n");
                pass++;
            } else { sb.append("[FAIL] CfStream：分片还原不符\n"); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] CfStream: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 18) AE7 CAN 通道(滤镜 0x794 配置 + ISO-TP 单帧写 + 01 00 00 流控;官方 11-22 会话逐字节)
        try {
            List<byte[]> setup = ZeehoRs485Ops.ae7CanSetupCommands();
            byte[] f3 = java.util.Arrays.copyOfRange(setup.get(3), 2, setup.get(3).length);
            byte[] f4 = java.util.Arrays.copyOfRange(setup.get(4), 2, setup.get(4).length);
            boolean okSetup = setup.size() == 6
                    && java.util.Arrays.equals(f3, Hex.parse("0801000007940000FFFF"))
                    && f4.length == 2 && (f4[0] & 0xFF) == 0x82 && (f4[1] & 0xFF) == 0x01;
            // 官方 11-22 会话逐字节向量:10 03=02 10 03+补零、27 02 key=06 27 02…、22 F1 90=03 22 F1 90…
            byte[] wSes = ZeehoRs485Ops.canUds("1003");
            boolean okSes = java.util.Arrays.equals(wSes, Hex.parse("010096" + "071408" + "021003" + "0000000000"));
            byte[] wKey = ZeehoRs485Ops.canUds("2702B0A60AC0");
            boolean okKey = java.util.Arrays.equals(wKey, Hex.parse("010096" + "071408" + "062702B0A60AC0" + "00"));
            byte[] wDid = ZeehoRs485Ops.canUds("22F190");
            boolean okDid = java.util.Arrays.equals(wDid, Hex.parse("010096" + "071408" + "0322F190" + "00000000"));
            byte[] wOdo = ZeehoRs485Ops.canUds("2E0309002710");
            boolean okOdo = java.util.Arrays.equals(wOdo, Hex.parse("010096" + "071408" + "062E0309002710" + "00"));
            byte[] fc = ZeehoRs485Ops.canFlowControl();
            boolean okFc = java.util.Arrays.equals(fc, Hex.parse("010000" + "071408" + "300814" + "0000000000"));
            if (okSetup && okSes && okKey && okDid && okOdo && okFc) {
                sb.append("[PASS] AE7 CAN 通道:滤镜 0794 + ISO-TP 单帧(02/03/06 PCI)+流控逐字节\n");
                pass++;
            } else { sb.append("[FAIL] AE7 CAN 通道:setup=").append(okSetup).append(" ses=").append(okSes).append(" key=").append(okKey).append(" did=").append(okDid).append(" odo=").append(okOdo).append(" fc=").append(okFc).append('\n'); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] AE7 CAN: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 19) VCI 安全访问 key 链路(官方 11-22 会话逐字节:fff0 帧×2 + fff7 解析×2 + L1 同型验证)
        try {
            byte[] q1 = ZeehoRs485Ops.l2Fff0SeedQuery(0x0011, Hex.parse("084CCE34"));
            byte[] q2 = ZeehoRs485Ops.l2Fff0SeedQuery(0x0015, Hex.parse("0191365F"));
            boolean okQ1 = java.util.Arrays.equals(q1, Hex.parse("55AA0011" + "000F" + "FFF0" + "01000C60DB80060006" + "084CCE34" + "0101" + "66"));
            boolean okQ2 = java.util.Arrays.equals(q2, Hex.parse("55AA0015" + "000F" + "FFF0" + "01000C60DB80060006" + "0191365F" + "0101" + "25"));
            // fff7 官方两种实抓布局
            byte[] k1 = ZeehoRs485Ops.parseFff7Key(Hex.parse("AA5500110008FFF7" + "01000004" + "B0A60AC0" + "37"));
            byte[] k2 = ZeehoRs485Ops.parseFff7Key(Hex.parse("AA5500150008FFF7" + "01000004" + "D00B3D58" + "51"));
            boolean okK1 = k1 != null && Hex.format(k1).replace(" ", "").equals("B0A60AC0");
            boolean okK2 = k2 != null && Hex.format(k2).replace(" ", "").equals("D00B3D58");
            // VCI 算出的 key 与本地 L1 完全一致(084CCE34→B0A60AC0、0191365F→D00B3D58)
            boolean okL1 = Uds.keyLevel1(0x084CCE34) == 0xB0A60AC0 && Uds.keyLevel1(0x0191365F) == 0xD00B3D58;
            if (okQ1 && okQ2 && okK1 && okK2 && okL1) {
                sb.append("[PASS] VCI key 链路:fff0(seq 0011/0015 逐字节) + fff7 双布局解析 + VCI key=本地 L1\n");
                pass++;
            } else { sb.append("[FAIL] VCI key 链路: q1=").append(okQ1).append(" q2=").append(okQ2).append(" k1=").append(okK1).append(" k2=").append(okK2).append(" l1=").append(okL1).append('\n'); fail++; }
        } catch (Throwable t) {
            sb.append("[FAIL] VCI key 链路: ").append(t.getMessage()).append('\n'); fail++;
        }

        // 20) AE7 CAN1 直读泛化(参数化滤镜/全通掩码/裸8B/流控/帧提取/统计/JSONL)
        try {
            List<byte[]> sFb70 = ZeehoRs485Ops.canSetupCommands(ZeehoRs485Ops.CAN_FB70_RX_ID, 0xFFFF);
            byte[] fFb70 = java.util.Arrays.copyOfRange(sFb70.get(3), 2, sFb70.get(3).length);
            List<byte[]> sAll = ZeehoRs485Ops.canSetupCommands(0x000, 0x0000);
            byte[] fAll = java.util.Arrays.copyOfRange(sAll.get(3), 2, sAll.get(3).length);
            byte[] rawCcp = ZeehoRs485Ops.canRawFrame(0x100, Hex.parse("0101000000000000"));
            byte[] fcFb70 = ZeehoRs485Ops.canFlowControl(ZeehoRs485Ops.CAN_FB70_TX_ID);
            byte[] rxSample = Hex.parse("010000" + "07A108" + "065003003201F400" + "010608" + "1122334455667788");
            List<CanBusProbe.CanFrame> targeted = CanBusProbe.extractCanFrames(rxSample, 0x7A1, 1000L);
            List<CanBusProbe.CanFrame> promisc = CanBusProbe.extractCanFrames(rxSample, -1, 1000L);
            CanBusProbe.SniffStats stats = new CanBusProbe.SniffStats();
            stats.reset(1000L);
            for (CanBusProbe.CanFrame cf : promisc) stats.record(cf);
            String jsonl = promisc.isEmpty() ? "" : promisc.get(0).toJsonl();
            boolean ok = java.util.Arrays.equals(fFb70, Hex.parse("0801000007A10000FFFF"))
                    && java.util.Arrays.equals(fAll, Hex.parse("08010000000000000000"))
                    && java.util.Arrays.equals(rawCcp, Hex.parse("010096" + "010008" + "0101000000000000"))
                    && java.util.Arrays.equals(fcFb70, Hex.parse("010000" + "072108" + "3008140000000000"))
                    && targeted.size() == 1 && targeted.get(0).canId == 0x7A1
                    && promisc.size() == 2 && promisc.get(1).canId == 0x106
                    && stats.totalFrames() == 2 && stats.uniqueIds() == 2
                    && jsonl.contains("\"id\":\"0x7A1\"") && jsonl.contains("\"dlc\":8");
            if (ok) {
                sb.append("[PASS] AE7 CAN1 直读:参数化滤镜/裸8B/流控/帧提取/SniffStats/JSONL\n");
                pass++;
            } else {
                sb.append("[FAIL] AE7 CAN1 直读: targeted=").append(targeted.size())
                        .append(" promisc=").append(promisc.size()).append('\n');
                fail++;
            }
        } catch (Throwable t) {
            sb.append("[FAIL] AE7 CAN1 直读: ").append(t.getMessage()).append('\n'); fail++;
        }

        sb.append("----------------------------------------\n");
        sb.append("结果：").append(pass).append(" 通过 / ").append(fail).append(" 失败\n");
        if (fail == 0) sb.append("协议内核就绪，可接入传输层。\n");
        else sb.append("存在失败项，检查上述 [FAIL]。\n");
        return sb.toString();
    }
}
