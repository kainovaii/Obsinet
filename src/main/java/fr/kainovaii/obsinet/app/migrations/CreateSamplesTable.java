package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateSamplesTable extends Migration
{
    @Override
    public void up()
    {
        createTable("samples", table -> {
            table.id();
            table.bigInteger("prefix_id").notNull();
            table.bigInteger("at").notNull();
            table.integer("span").notNull();
            table.integer("seconds").notNull();
            table.bigInteger("down").notNull();
            table.bigInteger("up").notNull();
        });
        raw("CREATE UNIQUE INDEX samples_slot ON samples (prefix_id, at, span)");
    }

    @Override
    public void down()
    {
        dropTable("samples");
    }
}
