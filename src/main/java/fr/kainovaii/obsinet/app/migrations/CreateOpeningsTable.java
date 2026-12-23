package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateOpeningsTable extends Migration
{
    @Override
    public void up()
    {
        createTable("openings", table -> {
            table.id();
            table.bigInteger("prefix_id").notNull();
            table.string("address").notNull();
            table.string("proto").notNull();
            table.integer("port").notNull();
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("openings");
    }
}
