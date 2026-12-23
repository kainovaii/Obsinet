package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreatePrefixesTable extends Migration
{
    @Override
    public void up()
    {
        createTable("prefixes", table -> {
            table.id();
            table.bigInteger("block_id").notNull();
            table.bigInteger("slot").notNull();
            table.string("cidr").notNull().unique();
            table.string("label").notNull();
            table.bigInteger("client_id");
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("prefixes");
    }
}
