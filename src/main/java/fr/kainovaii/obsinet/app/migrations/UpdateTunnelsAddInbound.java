package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class UpdateTunnelsAddInbound extends Migration
{
    @Override
    public void up()
    {
        addColumn("tunnels", "inbound", "INTEGER NOT NULL DEFAULT 0");
    }

    @Override
    public void down()
    {
        dropColumn("tunnels", "inbound");
    }
}
