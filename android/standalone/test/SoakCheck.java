package org.omaroid.surface;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

final class SoakCheck {
    private final Context context;
    private final Bundle result;
    private final long duration;
    private final boolean requireBattery;
    private long start, lastFrame, nextSample;
    private int cycles, peakThermal, peakTemperature=Integer.MIN_VALUE;
    private boolean green, stopped, batteryOnly=true;

    SoakCheck(Context context,Bundle result,String minutes,boolean requireBattery) {
        int length=Integer.parseInt(minutes);
        if (length<1 || length>240) throw new IllegalArgumentException("minutes must be 1..240");
        this.context=context;
        this.result=result;
        duration=length*60000L;
        this.requireBattery=requireBattery;
        sample();
    }

    long timeout() { return duration+90000; }

    void frame(int color) {
        if (stopped) return;
        if (Probe.near(color,0x00aa77)) green=true;
        if (green && Probe.near(color,0xed7733)) {
            green=false;
            cycles++;
            lastFrame=SystemClock.elapsedRealtime();
            if (start==0) start=lastFrame;
        }
    }

    private void sample() {
        Intent battery=context.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery==null) throw new AssertionError("No battery data");
        batteryOnly &= battery.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1)==0;
        int temperature=battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Integer.MIN_VALUE);
        peakTemperature=Math.max(temperature,peakTemperature);
        int thermal=context.getSystemService(PowerManager.class).getCurrentThermalStatus();
        peakThermal=Math.max(thermal,peakThermal);
        int percent=context.getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        result.putBoolean("batteryOnly",batteryOnly);
        if (requireBattery && !batteryOnly) throw new AssertionError("Battery test requires external power disconnected");
        if (temperature==Integer.MIN_VALUE || percent<0 || percent>100 || !battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT,false))
            throw new AssertionError("Missing battery telemetry");
        if (!result.containsKey("startPercent")) result.putInt("startPercent",percent);
        result.putInt("endPercent",percent);
        result.putInt("peakThermal",peakThermal);
        result.putInt("peakBatteryTenthsC",peakTemperature);
        if (thermal>=PowerManager.THERMAL_STATUS_SEVERE || temperature>=430 || percent<15)
            throw new AssertionError("Stopped for heat or low battery");
    }

    void tick(File runtime) throws IOException {
        if (stopped) return;
        long now=SystemClock.elapsedRealtime();
        boolean finished=start!=0 && lastFrame-start>=duration;
        if (now>=nextSample || finished) {
            sample();
            nextSample=now+10000;
        }
        if (start!=0 && now-lastFrame>45000) throw new AssertionError("No new probe cycle for 45 seconds");
        if (finished && runtime!=null) {
            Files.createFile(runtime.toPath().resolve("soak-stop"));
            result.putLong("observedMs",lastFrame-start);
            result.putInt("cycles",cycles);
            stopped=true;
        }
    }

    void verify() {
        if (!stopped || cycles<2) throw new AssertionError("Incomplete soak");
    }
}
