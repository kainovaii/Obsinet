package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateTunnelsTable extends Migration
{
    @Override
    public void up()
    {
        createTable("tunnels", table -> {
            table.id();
            table.bigInteger("prefix_id").notNull().unique();
            table.string("public_key").notNull();
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("tunnels");
    }
}
