package kr.codepocket.app;

import android.app.PendingIntent;
import android.content.*;
import android.hardware.usb.*;
import android.os.*;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class UsbPrintJob {
    private static final AtomicBoolean busy = new AtomicBoolean();
    private final Context context;
    private final UsbManager manager;
    private final UsbDevice device;
    private final byte[] job;
    private final Handler main = new Handler(Looper.getMainLooper());

    private static List<UsbDevice> attachedPrinters(UsbManager manager) {
        List<UsbDevice> printers = new ArrayList<>();
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (device.getVendorId()==0x04f9 && device.getProductId()==0x2074) printers.add(device);
        }
        return printers;
    }

    static String connectionStatus(Context context) {
        try {
            UsbManager manager = context.getSystemService(UsbManager.class);
            if (manager==null) return "PT-D600 · USB 확인 불가";
            int count = attachedPrinters(manager).size();
            if (count==0) return "PT-D600 · USB 미연결";
            if (count==1) return "PT-D600 · USB 연결됨";
            return "PT-D600 · USB "+count+"대 연결됨";
        } catch (SecurityException e) {
            return "PT-D600 · USB 확인 불가";
        }
    }

    static void start(Context context, byte[] job) throws IOException {
        UsbManager manager = context.getSystemService(UsbManager.class);
        if (manager==null) throw new IOException("이 기기에서 USB 서비스를 사용할 수 없습니다.");
        List<UsbDevice> printers = attachedPrinters(manager);
        if(printers.isEmpty()) throw new IOException("PT-D600 전원을 켜고 USB OTG 데이터 케이블로 연결해 주세요.");
        if(printers.size()>1) throw new IOException("출력할 PT-D600 한 대만 연결해 주세요.");
        UsbDevice device = printers.get(0);
        if(!busy.compareAndSet(false,true)) throw new IOException("이미 출력 요청을 처리하고 있습니다.");
        UsbPrintJob print = new UsbPrintJob(context.getApplicationContext(),manager,device,job);
        try {
            if(manager.hasPermission(device)) print.send();
            else print.requestAccess();
        } catch(RuntimeException e) {
            busy.set(false);
            throw new IOException("USB 장치 접근을 시작할 수 없습니다.",e);
        }
    }

    private UsbPrintJob(Context context,UsbManager manager,UsbDevice device,byte[] job) {
        this.context=context; this.manager=manager; this.device=device; this.job=job;
    }

    private void requestAccess() {
        String action=context.getPackageName()+".USB_PERMISSION."+UUID.randomUUID();
        PendingIntent reply=PendingIntent.getBroadcast(context,0,new Intent(action).setPackage(context.getPackageName()),
            PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE);
        AtomicBoolean handled=new AtomicBoolean();
        BroadcastReceiver receiver=new BroadcastReceiver(){
            @Override public void onReceive(Context ctx,Intent intent){
                if(!handled.compareAndSet(false,true))return;
                main.removeCallbacksAndMessages(null);
                try{context.unregisterReceiver(this);}catch(IllegalArgumentException ignored){}
                if(manager.hasPermission(device))send();
                else finish("USB 접근이 허용되지 않았습니다. 연결 상태와 권한을 확인해 주세요.");
            }
        };
        if(Build.VERSION.SDK_INT>=33)context.registerReceiver(receiver,new IntentFilter(action),Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(receiver,new IntentFilter(action));
        try {
            manager.requestPermission(device,reply);
        }catch(RuntimeException e){
            if(handled.compareAndSet(false,true)){
                try{context.unregisterReceiver(receiver);}catch(IllegalArgumentException ignored){}
            }
            reply.cancel();throw e;
        }
        main.postDelayed(()->{
            if(!handled.compareAndSet(false,true))return;
            try{context.unregisterReceiver(receiver);}catch(IllegalArgumentException ignored){}
            reply.cancel();
            finish("USB 권한 요청이 만료되었습니다. 다시 출력해 주세요.");
        },120000);
    }

    private void finish(String message) {
        busy.set(false);
        main.post(()->Toast.makeText(context,message,Toast.LENGTH_LONG).show());
    }

    private void send() {
        Toast.makeText(context,"PT-D600 출력 상태를 확인하고 있습니다.",Toast.LENGTH_SHORT).show();
        new Thread(()->{
            try { transfer(); finish("PT-D600이 라벨 1장 출력 완료를 보고했습니다."); }
            catch(IOException e){finish(e.getMessage());}
            catch(RuntimeException e){finish("USB 연결이 중단되었습니다. 재출력 전에 라벨을 확인해 주세요.");}
        },"PT-D600-print").start();
    }

    private void transfer() throws IOException {
        UsbDeviceConnection connection=manager.openDevice(device);
        try {
            if(connection==null)throw new IOException("PT-D600 USB 연결을 열 수 없습니다.");
            for(int i=0;i<device.getInterfaceCount();i++){
                UsbInterface port=device.getInterface(i);
                UsbEndpoint in=null,out=null;
                for(int j=0;j<port.getEndpointCount();j++){
                    UsbEndpoint ep=port.getEndpoint(j);
                    if(ep.getType()!=UsbConstants.USB_ENDPOINT_XFER_BULK)continue;
                    if(ep.getDirection()==UsbConstants.USB_DIR_IN)in=ep; else out=ep;
                }
                if(in==null || out==null)continue;
                if(!connection.claimInterface(port,true))throw new IOException("다른 앱의 프린터 연결을 종료한 후 다시 시도해 주세요.");
                try{
                    write(connection,out,new byte[]{27,105,83});
                    byte[] state=awaitStatus(connection,in,0,4000);
                    if(state[19]!=0)throw new IOException("프린터가 사용 중입니다.");
                    if(state[10]!=24)throw new IOException("24 mm 테이프를 장착해 주세요.");
                    write(connection,out,job);
                    awaitStatus(connection,in,1,25000);
                }finally{connection.releaseInterface(port);}
                return;
            }
            throw new IOException("PT-D600 USB 인쇄 인터페이스를 찾지 못했습니다.");
        }finally{if(connection!=null)connection.close();}
    }

    private static void write(UsbDeviceConnection c,UsbEndpoint out,byte[] data)throws IOException {
        for(int pos=0;pos<data.length;){
            int n=c.bulkTransfer(out,data,pos,Math.min(16384,data.length-pos),5000);
            if(n<=0)throw new IOException("USB 전송이 중단됐습니다. 다시 누르기 전에 출력물을 확인해 주세요.");
            pos+=n;
        }
    }

    private static byte[] awaitStatus(UsbDeviceConnection c,UsbEndpoint in,int expected,int timeout)throws IOException {
        long end=SystemClock.elapsedRealtime()+timeout;
        byte[] packet=new byte[32];
        int offset=0;
        while(SystemClock.elapsedRealtime()<end){
            int count=c.bulkTransfer(in,packet,offset,32-offset,500);
            if(count<=0){SystemClock.sleep(40);continue;}
            offset+=count;
            if(offset<32)continue;
            offset=0;
            if((packet[0]&255)!=128 || packet[1]!=32)throw new IOException("프린터 상태 응답을 읽을 수 없습니다.");
            if(packet[8]!=0 || packet[9]!=0 || packet[18]==2)
                throw new IOException(String.format(java.util.Locale.ROOT,"프린터 오류 (%02X/%02X). 테이프와 덮개, 프린터 화면을 확인해 주세요.",packet[8]&255,packet[9]&255));
            if(packet[18]==expected)return packet;
        }
        throw new IOException(expected==0?"PT-D600이 응답하지 않습니다. 전원과 케이블을 확인해 주세요.":
            "인쇄 완료 응답을 받지 못했습니다. 재출력 전에 실제 라벨을 확인해 주세요.");
    }
}
