package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateBlocksTable extends Migration
{
    @Override
    public void up()
    {
        createTable("blocks", table -> {
            table.id();
            table.string("name").notNull();
            table.string("cidr").notNull().unique();
            table.integer("assign_length").notNull().defaultValue(64);
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("blocks");
    }
}
