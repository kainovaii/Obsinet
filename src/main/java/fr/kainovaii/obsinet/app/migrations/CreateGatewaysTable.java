package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateGatewaysTable extends Migration
{
    @Override
    public void up()
    {
        createTable("gateways", table -> {
            table.id();
            table.bigInteger("prefix_id").notNull().unique();
            table.string("token_hash").notNull().unique();
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("gateways");
    }
}
