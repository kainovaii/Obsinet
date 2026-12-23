package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class UpdateClientsAddSuspended extends Migration
{
    @Override
    public void up()
    {
        addColumn("clients", "suspended", "INTEGER NOT NULL DEFAULT 0");
    }

    @Override
    public void down()
    {
        dropColumn("clients", "suspended");
    }
}
