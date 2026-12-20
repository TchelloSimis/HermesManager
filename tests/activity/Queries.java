package br.com.tchello.pace;

/** Dump production SQL for execution by the host SQLite test (no Android calls). */
public final class Queries {
    public static void main(String[] args){
        long start=100*86400+1800;
        for(String table:new String[]{"ledger","detail","archive","act"}){
            for(int group=0;group<4;group++)for(boolean byCost:new boolean[]{false,true}){
                ActivityRows.SetOfRows day=new ActivityRows.SetOfRows(table,start,start+86400,group,false);
                ActivityRows.SetOfRows hour=day.hour(1);
                System.out.println(day.select()+day.where);
                System.out.println(day.hoursSql());
                System.out.println(hour.select()+hour.where);
                System.out.println(hour.rank(day.events?0:(byCost?ActivityRows.API_COST:2),0,18));
            }
        }
    }
}
