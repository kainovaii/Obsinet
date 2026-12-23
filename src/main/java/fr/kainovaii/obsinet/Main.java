package fr.kainovaii.obsinet;

import com.obsidian.core.core.Obsidian;
import fr.kainovaii.obsinet.app.traffic.TrafficSampler;

public class Main
{
    public static void main(String[] args)
    {
        Obsidian.run(Main.class, args);
        TrafficSampler.start();
    }
}
