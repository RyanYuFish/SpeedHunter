package com.github.speedhunter.mirror;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.media.projection.*;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.*;
import android.os.*;
import androidx.core.app.NotificationCompat;
import com.github.speedhunter.R;
import com.github.speedhunter.ota.*;
import java.net.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import api.*;

/** Owns discovery, EC, capture and transport. No official app or Xposed calls. */
public final class StandaloneMirrorService extends Service implements CarP2p.Listener {
    private static volatile boolean projectionActive;
    public static boolean isActive() { return projectionActive; }
    public static final String STATE="com.github.speedhunter.mirror.STATE";
    public static final String START="start", STOP="stop", QUERY="query", SELECT="select";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final List<WifiP2pDevice> peers=new ArrayList<>();
    private CarP2p p2p;
    private MirrorRequest qr;
    private boolean smooth=true;
    /** 用户选择的档位；25.x 高刷档为 60fps，编码器不支持时 ScreenEncoder 回退。 */
    private int targetFps=60;
    /** 当前 EC 会话实际使用的帧率；无出帧时按 60→30→15 自动降档。 */
    private int effectiveFps=60;
    private int fallbackLevel;
    private String targetMac;
    private InetAddress peerHost, peerLocal;
    private int videoWidth, videoHeight;
    private long frameWatchGeneration, compatGeneration;
    private double inputAt, previousInputs;
    private long previousEncoded,previousSubmitted;
    private android.hardware.display.DisplayManager displays;
    private int rotation=-1;
    private final android.hardware.display.DisplayManager.DisplayListener displayListener=new android.hardware.display.DisplayManager.DisplayListener() {
        public void onDisplayAdded(int id) { }
        public void onDisplayRemoved(int id) { }
        public void onDisplayChanged(int id) {
            if(id!=android.view.Display.DEFAULT_DISPLAY || !active || displays==null) return;
            android.view.Display d=displays.getDisplay(id);if(d==null) return;
            int next=d.getRotation(); if(next==rotation) return;rotation=next;
            MobileSession s=session;if(s!=null) s.resetVideoStream();
            if(encoder!=null) encoder.requestSync();
            publish("屏幕方向已变化，清理旧预测帧并请求新关键帧");
        }
    };
    private MediaProjection projection;
    private ScreenEncoder encoder;
    private volatile MobileSession session;
    private volatile Socket initSocket;
    private volatile boolean active;
    private boolean connecting, handshake, stopping, ownsGroup, sentFrames;
    private WifiP2pDevice selected;
    private int addressRetries;
    private int portConflictRetries;
    private boolean useExistingGroup;
    private boolean groupLossPending, groupRestored;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;
    private String status="就绪 · 独立投屏未启动";
    private volatile long generation;
    private final Runnable noFrameWatchdog = () -> {
        if (!active || generation != frameWatchGeneration || sentFrames) return;
        stopMirror("120 秒内未能传输视频，已停止；请保持仪表在投屏二维码页后重试");
    };
    private final Runnable compatWatch = () -> {
        if (!active || generation != compatGeneration || sentFrames) return;
        restartWithLowerFps("15 秒未出帧");
    };
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i,int flags,int startId) {
        if(i==null) { stopSelf(); return START_NOT_STICKY; }
        String action=i.getAction();
        if(STOP.equals(action)) { stopMirror("已停止独立投屏"); return START_NOT_STICKY; }
        if(QUERY.equals(action)) {
            if(!active && !stopping) {
                String last=getSharedPreferences("mirror_runtime",MODE_PRIVATE).getString("lastStopReason",null);
                if(last!=null) status="上次结束："+last;
            }
            publish(status); if(!active && !stopping) stopSelf(); return START_NOT_STICKY; }
        if(SELECT.equals(action)) {
            String mac=i.getStringExtra("mac");
            if(active && !connecting && !handshake) for(WifiP2pDevice d:peers)
                if(macEquals(d.deviceAddress,mac)) {
                    if(targetMac!=null && !macEquals(targetMac,mac))
                        publish("手动选择了非二维码目标 "+mac+"；请确认仪表屏幕设备 MAC");
                    connect(d); break;
                }
            return START_NOT_STICKY;
        }
        if(!START.equals(action)) { if(!active) stopSelf(); return START_NOT_STICKY; }
        if(active || stopping) { publish("已有投屏会话，请先停止后重试"); return START_NOT_STICKY; }
        try {
            String qrUrl=i.getStringExtra("url");
            String selectedMac=i.getStringExtra("p2pMac");
            useExistingGroup=i.getBooleanExtra("p2pConnected",false);
            if(qrUrl!=null && !qrUrl.trim().isEmpty()) qr=MirrorRequest.parse(qrUrl);
            else qr=MirrorRequest.forPeer(i.getStringExtra("peerName"), selectedMac);
            smooth=i.getBooleanExtra("smooth",true);
            int requested=i.getIntExtra("targetFps",60);
            targetFps=Math.max(10, Math.min(60, requested));
            effectiveFps=targetFps; fallbackLevel=0; portConflictRetries=0;
            targetMac=(selectedMac==null || selectedMac.trim().isEmpty())
                    ? qr.mac : MirrorRequest.normalizeMac(selectedMac);
            if(useExistingGroup) {
                selected=new WifiP2pDevice();
                selected.deviceAddress=targetMac;
                selected.deviceName=qr.name;
            }
            peerHost=null; peerLocal=null;
            videoWidth=0; videoHeight=0;
            inputAt=0;previousInputs=0;previousEncoded=0;previousSubmitted=0;
            Intent consent=Build.VERSION.SDK_INT>=33 ? i.getParcelableExtra("consent",Intent.class) : i.getParcelableExtra("consent");
            if(consent==null || i.getIntExtra("result",0)!=Activity.RESULT_OK) throw new IllegalArgumentException("缺少本次屏幕授权");
            NotificationManager nm=getSystemService(NotificationManager.class);
            if(Build.VERSION.SDK_INT>=26) nm.createNotificationChannel(new NotificationChannel("mirror","仪表独立投屏",NotificationManager.IMPORTANCE_LOW));
            PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,com.github.speedhunter.ui.MainActivity.class).putExtra(com.github.speedhunter.ui.MainActivity.EXTRA_TAB,R.id.nav_mirror),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,getClass()).setAction(STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification notification=new NotificationCompat.Builder(this,"mirror").setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle("SpeedHunter 独立投屏").setContentText("正在共享屏幕，点击停止可结束")
                    .setOngoing(true).setContentIntent(open).addAction(0,"停止投屏",stop).build();
            if(Build.VERSION.SDK_INT>=29) startForeground(409,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            else startForeground(409,notification);
            active=true; projectionActive=true; sentFrames=false; generation++;
            groupLossPending=false; groupRestored=false;
            // 投屏期间持有高性能 Wi-Fi 锁 + 组播锁：锁屏 / 后台时系统不会把 P2P 链路降速或掐断。
            try {
                WifiManager wm=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
                if(wm!=null) {
                    wifiLock=wm.createWifiLock(Build.VERSION.SDK_INT>=29
                            ?WifiManager.WIFI_MODE_FULL_HIGH_PERF:WifiManager.WIFI_MODE_FULL,"SpeedHunterMirror");
                    wifiLock.setReferenceCounted(false); wifiLock.acquire();
                    multicastLock=wm.createMulticastLock("SpeedHunterMirror");
                    multicastLock.setReferenceCounted(false); multicastLock.acquire();
                }
            } catch(Throwable ignored) { }
            final long startedGeneration=generation;
            scheduleNoFrameWatch(startedGeneration);
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,consent);
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { if(active) stopMirror("系统已结束屏幕共享"); }
            },main);
            encoder=new ScreenEncoder(projection, bytes -> {
                MobileSession s=session; if(s!=null && active) s.pushFrame(bytes);
            },error -> main.post(() -> stopMirror(error)), message -> main.post(() -> { if(active) publish(message); }),
              smooth, perf -> {}, targetFps);
            displays=getSystemService(android.hardware.display.DisplayManager.class);
            android.view.Display d=displays.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            rotation=d==null?-1:d.getRotation();
            displays.registerDisplayListener(displayListener,main);
            p2p=new CarP2p(this,main,this);
            publish((smooth?"连续帧模式 "+effectiveFps+"fps":"关键帧兼容模式")
                    +" · "+(useExistingGroup ? "复用投屏页已连接的 P2P 组" : "正在扫描仪表")
                    +"："+qr.name
                    +(targetMac==null ? "（按设备名匹配）" : "（目标 MAC "+targetMac+"）"));
            if(useExistingGroup) {
                final long groupGeneration=generation;
                p2p.refreshGroup();
                main.postDelayed(() -> {
                    if(active && groupGeneration==generation && !connecting && !handshake && p2p!=null) {
                        publish("未读到已建 P2P 组，回退到服务内扫描；可在投屏页点「扫描仪表」后重试");
                        p2p.scan();
                    }
                },1500);
            } else p2p.scan();
        } catch(Throwable e) { stopMirror("启动失败："+e.getMessage()); }
        return START_NOT_STICKY;
    }
    @Override public void onLine(String line) { if(active) publish(line.replace("OTA","投屏")); }
    @Override public void onPeers(List<WifiP2pDevice> list) {
        peers.clear(); peers.addAll(list);
        if(active && !connecting && !handshake) {
            WifiP2pDevice target=pickExpectedPeer(list);
            if(target!=null) { connect(target); return; }
            StringBuilder sb=new StringBuilder("发现 ").append(list.size()).append(" 台，暂无可信目标");
            if(targetMac!=null) sb.append("（二维码 MAC ").append(targetMac).append(" 未出现）");
            else sb.append("（二维码名称 ").append(qr.name).append(" 未出现）");
            for(int n=0;n<Math.min(3,list.size());n++)
                sb.append("\n候选 ").append(list.get(n).deviceName).append(" / ").append(list.get(n).deviceAddress);
            sb.append("\n可点「选择仪表」手动指定，勿连接陌生设备");
            publish(sb.toString());
        }
    }
    /** QR MAC wins; otherwise accept only an exact name match. Never auto-pair a random peer. */
    private WifiP2pDevice pickExpectedPeer(List<WifiP2pDevice> list) {
        if(targetMac!=null) {
            for(WifiP2pDevice d:list) if(macEquals(targetMac,d.deviceAddress)) return d;
            return null;
        }
        WifiP2pDevice found=null;
        for(WifiP2pDevice d:list) if(qr.name.equals(d.deviceName)) {
            if(found==null || d.status==WifiP2pDevice.CONNECTED) found=d;
        }
        return found;
    }
    private static boolean macEquals(String a,String b) { return MirrorRequest.macEquals(a,b); }
    /** Android/Go surface TCP resets as these strings; they are per-connection, not session-fatal. */
    private static boolean isTransportReset(String message) {
        if(message==null) return false;
        String text=message.toLowerCase(Locale.ROOT);
        return text.contains("software caused connection abort")
                || text.contains("connection reset")
                || text.contains("connection aborted")
                || text.contains("broken pipe")
                || text.contains("econnreset")
                || text.contains("econnaborted");
    }
    /** Route link resets through tier retry instead of killing a still-valid projection/P2P session. */
    private void handleFatalProtocolError(String message,long current) {
        if(!active || current!=generation) return;
        if(isTransportReset(message)) restartWithLowerFps("EC 链路被重置，自动重连："+message);
        else stopMirror("EC 通道中断："+message);
    }
    private void connect(WifiP2pDevice d) {
        selected=d; addressRetries=0; connecting=true;
        publish("正在配对："+d.deviceName+" / "+d.deviceAddress); p2p.connect(d);
        long current=generation;
        main.postDelayed(() -> { if(active && current==generation && connecting && !handshake) {
            connecting=false; publish("配对尚未完成，请在仪表确认，或停止后重试");
        } },35000);
    }
    @Override public void onGroup(WifiP2pInfo info,WifiP2pGroup group) {
        if(!active) return;
        if(!info.groupFormed) { if(handshake) handleGroupLoss(); return; }
        if(handshake) { groupRestored=true; return; }   // 瞬断后恢复：取消待执行的停止
        if(!connecting && !useExistingGroup) return;
        if(group==null) { retryAddress(); return; }
        if(!info.isGroupOwner) {
            WifiP2pDevice owner=group.getOwner();
            String ownerMac=owner==null?null:owner.deviceAddress;
            boolean selectedMatches = selected==null
                    || macEquals(selected.deviceAddress,ownerMac)
                    || (owner!=null && selected.deviceName!=null
                        && !selected.deviceName.isEmpty() && selected.deviceName.equals(owner.deviceName));
            boolean qrMatches = targetMac==null || macEquals(targetMac,ownerMac);
            if(!selectedMatches || !qrMatches) {
                publish("现有 P2P 组与二维码仪表不匹配（组主 "+ownerMac+"），正在断开旧组并重新扫描");
                if(p2p!=null) p2p.disconnect();
                main.postDelayed(() -> { if(active && p2p!=null) p2p.scan(); },800);
                return;
            }
        }
        ownsGroup=true;
        if(info.isGroupOwner) { stopMirror("手机成为组主，无法定位仪表 EC 地址；请让仪表停留投屏二维码页后重试"); return; }
        try {
            InetAddress host=info.groupOwnerAddress;
            if(!(host instanceof Inet4Address) || !host.isSiteLocalAddress()) throw new IllegalStateException("仪表地址无效");
            InetAddress local=null;
            NetworkInterface nif=NetworkInterface.getByName(group.getInterface());
            if(nif!=null) for(InterfaceAddress a:nif.getInterfaceAddresses())
                if(a.getAddress() instanceof Inet4Address && a.getAddress().isSiteLocalAddress()) { local=a.getAddress(); break; }
            if(local==null) { retryAddress(); return; }
            peerHost=host; peerLocal=local;
            handshake=true; ownsGroup=true;
            publish("P2P 已连接；正在建立 EC/PXC 握手（尚未出画面）");
            final long current=generation;
            worker.execute(() -> startProtocol(peerHost,peerLocal,current,effectiveFps));
        } catch(Exception e) { stopMirror("连接失败："+e.getMessage()); }
    }
    /** 仪表 P2P 偶发瞬断：给 3 秒恢复窗口，期间不拆 MediaProjection / EC 会话。 */
    private void handleGroupLoss() {
        if(groupLossPending) return;
        groupLossPending=true; groupRestored=false;
        final long current=generation;
        publish("Wi-Fi Direct 瞬断，等待 3 秒确认是否恢复…");
        main.postDelayed(() -> {
            if(!active || current!=generation) return;
            if(p2p!=null) p2p.refreshGroup();
            main.postDelayed(() -> {
                groupLossPending=false;
                if(!active || current!=generation) return;
                if(!groupRestored && handshake) stopMirror("Wi-Fi Direct 连接已断开，投屏已停止");
            },3000);
        },500);
    }
    private void retryAddress() {
        if(++addressRetries>20) { stopMirror("P2P 地址未就绪，请停止后重试"); return; }
        main.postDelayed(() -> { if(active && p2p!=null && !handshake) p2p.refreshGroup(); },500);
    }
    private static boolean isAddressInUse(String message) {
        if(message==null) return false;
        String text=message.toLowerCase(Locale.ROOT);
        return text.contains("address already in use") || text.contains("eaddrinuse");
    }
    /** 10920/10921 被 com.cfmoto:io.rong.push 常驻占用时，Go 反向服务无法 bind。 */
    private static String busyReversePort(InetAddress local) {
        int[] ports={10920,10921,10922};
        for(int port:ports) {
            try(ServerSocket probe=new ServerSocket()) {
                probe.setReuseAddress(false);
                probe.bind(new InetSocketAddress(local,port),1);
            } catch(java.net.BindException e) {
                return port+" ("+e.getMessage()+")";
            } catch(java.io.IOException ignored) { }
        }
        return null;
    }
    /** 已连接设备实证：com.cfmoto 的 io.rong.push 后台进程持有 10920/10921 wildcard。 */
    private void forceFreeReversePorts() {
        publish("检测到旧投屏会话占用 10920/10921，正在断开旧投屏组并切换到本次会话…");
        try {
            ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
            if(am!=null) am.killBackgroundProcesses("com.cfmoto");
        } catch(Throwable ignored) { }
        runMirrorSu("am kill com.cfmoto");
        sleepQuiet(350);
        runMirrorSu("kill -9 $(pidof io.rong.push) 2>/dev/null");
        runMirrorSu("am force-stop com.cfmoto");
        sleepQuiet(450);
    }
    private static boolean runMirrorSu(String cmd) {
        try {
            java.lang.Process p=new ProcessBuilder("su","-c",cmd).start();
            if(!p.waitFor(3,TimeUnit.SECONDS)) { p.destroy(); return false; }
            return p.exitValue()==0;
        } catch(Throwable t) { return false; }
    }
    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch(InterruptedException ignored) { }
    }
    private boolean ensureReversePortsFree(InetAddress local) {
        for(int attempt=0;attempt<3;attempt++) {
            String busy=busyReversePort(local);
            if(busy==null) return true;
            publish("投屏端口 "+busy+" 被占用，尝试断开旧投屏会话（"+(attempt+1)+"/3）");
            forceFreeReversePorts();
        }
        return busyReversePort(local)==null;
    }
    private void startProtocol(InetAddress host,InetAddress local,long current,int sessionFps) {
        MobileSession s=null;
        try {
            if(!ensureReversePortsFree(local)) {
                main.post(() -> { if(active && current==generation)
                    stopMirror("投屏端口 10920/10921/10922 仍被占用；请在系统设置强制停止官方 App 后重试"); });
                return;
            }
            effectiveFps=sessionFps;
            final int fps=sessionFps;
            MobileConfig config=Api.newMobileConfig(null,fps,25,5,3,1);
            config.setContinuousVideo(smooth);
            s=Api.newMobileSession(config,new MobileCallback() {
                public void onError(String message,boolean fatal) { main.post(() -> {
                    if(current!=generation || !active) return;
                    if(fatal) handleFatalProtocolError(message,current); else publish("协议提示："+message);
                }); }
                // Go sends OnError before StopStream, but the two callbacks race on main.
                // Let a transport-reset OnError win so it can retry instead of stopping here.
                public void onStopped() { main.postDelayed(() -> {
                    if(active && current==generation) stopMirror("EC 会话已结束");
                },250); }
                public void onEvent(long time,long source,long command,byte[] payload) {
                    main.post(() -> {
                        if(!active || current!=generation) return;
                        if(source==5 || (source==3 && command==112)) { if(encoder!=null) encoder.requestSync(); }
                        else if(source==6 && payload!=null) { showPerformance(payload); }
                        else if(source==3 && command==16 && payload!=null && payload.length>=4) {
                            ByteBuffer b=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
                            int w=(b.getShort(0)&65535)/16*16,h=(b.getShort(2)&65535)/16*16;
                            if(w<16) w=800; if(h<16) h=384;
                            if(payload.length>=12 && b.getInt(8)!=0 && b.getInt(8)!=2) { stopMirror("仪表请求非 H.264 编码，暂不支持"); return; }
                            videoWidth=w; videoHeight=h;
                            if(encoder!=null) { encoder.setTargetFps(effectiveFps); encoder.configure(w,h); }
                            publish("仪表已请求屏幕："+w+"×"+h+"；正在启动 "+effectiveFps+"fps H.264 编码");
                        } else if(source==4 && payload!=null) {
                            sentFrames=true; main.removeCallbacks(compatWatch);
                            publish("已向仪表发送 "+new String(payload,java.nio.charset.StandardCharsets.US_ASCII)+" 帧；请确认仪表画面");
                        }
                    });
                }
            });
            if(!active || current!=generation) { s.stopSession(); return; }
            session=s;
            s.configurePhone(Build.BRAND,Build.MODEL,String.valueOf(Build.VERSION.SDK_INT));
            s.setLocalAddress(local.getHostAddress());
            s.setECHost(Api.newStreamHost(host.getHostAddress(),"10930","com.cfmoto"));
            try(Socket socket=new Socket()) {
                initSocket=socket; socket.bind(new InetSocketAddress(local,0)); socket.connect(new InetSocketAddress(host,10930),5000);
                try(ParcelFileDescriptor fd=ParcelFileDescriptor.fromSocket(socket)) { s.startSessionWithSocketFd(fd.detachFd()); }
            } finally { initSocket=null; }
            main.post(() -> {
                if(active && current==generation) {
                    scheduleCompatWatch(current);
                    publish("EC/PXC 握手完成（"+fps+"fps）；等待仪表拉取视频（尚未确认出画面）");
                }
            });
        } catch(Throwable e) { main.post(() -> { if(active && current==generation) {
            String message="独立投屏失败："+e.getMessage();
            if(isAddressInUse(message)) {
                MobileSession failed=session; session=null;
                try { if(failed!=null) failed.stopSession(); } catch(Throwable ignored) { }
                if(++portConflictRetries<=2) {
                    publish("旧投屏会话仍占用端口，已断开，正在重新接管当前投屏（"+portConflictRetries+"/2）");
                    worker.execute(() -> startProtocol(host,local,current,sessionFps));
                } else stopMirror("投屏端口被旧会话占用，已尝试 2 次仍未释放；请强制停止官方 App 后重试");
                return;
            }
            if(isTransportReset(message)) restartWithLowerFps("EC 连接被重置，自动降档重试："+e.getMessage());
            else stopMirror(message);
        } }); }
    }
    private void scheduleNoFrameWatch(long current) {
        frameWatchGeneration=current;
        main.removeCallbacks(noFrameWatchdog);
        main.postDelayed(noFrameWatchdog,120000);
    }
    private void scheduleCompatWatch(long current) {
        compatGeneration=current;
        main.removeCallbacks(compatWatch);
        main.postDelayed(compatWatch,15000);
    }
    /** Geometry-panel style tier retry: keep P2P + MediaProjection, restart only EC/encoder. */
    private void restartWithLowerFps(String reason) {
        int next = effectiveFps>=60 ? 30 : (effectiveFps>15 ? 15 : 0);
        if(next<=0 || peerHost==null || peerLocal==null) {
            stopMirror(reason+"；已无可降档位，请确认仪表停在投屏二维码页后重试");
            return;
        }
        fallbackLevel++;
        effectiveFps=next; sentFrames=false;
        MobileSession old=session; session=null;
        generation++;
        final long current=generation;
        publish(reason+"；保持 P2P 与屏幕授权，自动降档到 "+next+"fps 重试（"+fallbackLevel+"）");
        if(encoder!=null) {
            encoder.setTargetFps(next);
            if(videoWidth>0 && videoHeight>0) encoder.configure(videoWidth,videoHeight);
            encoder.requestSync();
        }
        worker.execute(() -> {
            try { if(old!=null) old.stopSession(); } catch(Throwable ignored) { }
            if(active && current==generation) startProtocol(peerHost,peerLocal,current,next);
        });
        scheduleNoFrameWatch(current);
    }
    private void showPerformance(byte[] payload) {
        try {
            org.json.JSONObject p=new org.json.JSONObject(new String(payload,java.nio.charset.StandardCharsets.UTF_8));
            double now=SystemClock.elapsedRealtime(), inputs=p.optDouble("inputs",0);
            ScreenEncoder.Snapshot c=encoder==null?null:encoder.snapshot();
            boolean warm=inputAt>0 && c!=null && now>inputAt;
            double seconds=warm?(now-inputAt)/1000:1;
            String raw=warm?String.format(java.util.Locale.ROOT,"%.1f",(c.encoded-previousEncoded)/seconds):"统计中";
            String submitted=warm?String.format(java.util.Locale.ROOT,"%.1f",(c.submitted-previousSubmitted)/seconds):"统计中";
            String input=warm&&smooth?String.format(java.util.Locale.ROOT,"%.1f",(inputs-previousInputs)/seconds):"—";
            if(c!=null) {previousEncoded=c.encoded;previousSubmitted=c.submitted;}
            previousInputs=inputs;inputAt=now;
            String text=String.format(java.util.Locale.ROOT,
                "%s · 目标 %d fps\n同窗编码 %s · 提交 %s · 入队 %s fps\n发送 %.1f fps · 仪表请求 %.1f 次/秒\nTCP 写入 %.1f ms/帧 · %.0f kbps\n队列 %d 帧 / %.0f ms · 丢弃累计 %d 帧\n%s · 距最近输出 %s\n发送率不代表仪表解码/显示帧率",
                smooth?"连续帧":"关键帧兼容",effectiveFps,raw,submitted,input,p.optDouble("sentFps"),
                p.optDouble("pollFps"),p.optDouble("writeMs"),p.optDouble("kbps"),p.optInt("depth"),
                p.optDouble("ageMs"),p.optLong("drops"),c==null?"等待编码":c.codec,
                c==null||c.lastOutput==0?"尚无输出":String.format(java.util.Locale.ROOT,"%.0f ms",now-c.lastOutput));
            sendBroadcast(new Intent(STATE).setPackage(getPackageName()).putExtra("perf",text));
        } catch(org.json.JSONException ignored) { }
    }
    private void publish(String text) {
        status=text;
        Intent out=new Intent(STATE).setPackage(getPackageName()).putExtra("message",text);
        String[] names=new String[peers.size()], macs=new String[peers.size()];
        for(int n=0;n<peers.size();n++) { names[n]=peers.get(n).deviceName; macs[n]=peers.get(n).deviceAddress; }
        sendBroadcast(out.putExtra("names",names).putExtra("macs",macs)
                .putExtra("targetMac",targetMac));
    }
    private void stopMirror(String reason) {
        if(stopping) return;
        active=false; projectionActive=false; generation++; stopping=true;
        main.removeCallbacks(noFrameWatchdog);
        main.removeCallbacks(compatWatch);
        getSharedPreferences("mirror_runtime",MODE_PRIVATE).edit().putString("lastStopReason",reason).apply();
        if(displays!=null) { displays.unregisterDisplayListener(displayListener);displays=null; }
        publish(reason);
        try { if(wifiLock!=null) wifiLock.release(); } catch(Throwable ignored) {} wifiLock=null;
        try { if(multicastLock!=null) multicastLock.release(); } catch(Throwable ignored) {} multicastLock=null;
        Socket socket=initSocket; if(socket!=null) try { socket.close(); } catch(Exception ignored) {}
        MobileSession s=session; session=null;
        new Thread(() -> { if(s!=null) try { s.stopSession(); } catch(Exception ignored) {}
            main.post(() -> {
                Runnable finish=() -> main.post(() -> {
                    if(projection!=null) { projection.stop(); projection=null; }
                    if(p2p!=null) { if(ownsGroup) p2p.disconnect(); p2p.close(); p2p=null; }
                    ownsGroup=false; connecting=false; handshake=false; stopping=false;
                    stopForeground(true); stopSelf();
                });
                if(encoder!=null) { ScreenEncoder old=encoder; encoder=null; old.close(finish); } else finish.run();
            });
        },"MirrorStop").start();
    }
    @Override public void onDestroy() { if(active) stopMirror("投屏服务已结束"); worker.shutdown(); main.removeCallbacksAndMessages(null); super.onDestroy(); }
}
