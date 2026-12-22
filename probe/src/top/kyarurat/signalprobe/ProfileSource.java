package top.kyarurat.signalprobe;

/** Only fixed mode names and slot numbers are allowed in diagnostic output. */
final class ProfileSource {
    final String mode;
    final int sharedSlot, slot;
    private final String title;

    ProfileSource(String mode,int sharedSlot,int slot){
        switch(mode==null?"":mode){
            case "follow": title="跟随共享";break;
            case "location": title="独立定位，其他项目跟随共享";break;
            case "snapshot": title="独立快照";break;
            case "shared": title="共享配置（兼容模式）";break;
            default: title="来源未提供";mode="unknown";
        }
        this.mode=mode;
        this.sharedSlot=valid(sharedSlot);
        this.slot=valid(slot);
    }
    private static int valid(int value){return value>=1 && value<=10?value:0;}
    private static String number(int value){return value==0?"未应用":String.valueOf(value);}
    String description(){
        return "配置来源  ·  "+title+("unknown".equals(mode)?"":
                "\n生效槽位  "+number(slot)+"  ·  共享槽位  "+number(sharedSlot));
    }
    String diagnostic(){return "profileMode="+mode+" sharedSlot="+sharedSlot;}
}
