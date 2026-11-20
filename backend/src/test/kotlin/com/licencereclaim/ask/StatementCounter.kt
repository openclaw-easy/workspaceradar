package com.licencereclaim.ask

import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.jdbc.datasource.DelegatingDataSource
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import javax.sql.DataSource

/**
 * Ruling 334: counts the SQL statements the current thread creates, for Ask Radar's statement ceilings. The app's [DataSource]
 * is wrapped once ([Wrapper]); every connection it hands out counts `prepareStatement`, `prepareCall` and `createStatement` on
 * the thread that asked, and forwards everything else untouched.
 */
object StatementCounter {
    private val count = ThreadLocal.withInitial { 0 }

    /** The statements [block] issued on this thread, with its result. */
    fun <T> counting(block: () -> T): Pair<T, Int> {
        val before = count.get()
        val result = block()
        return result to (count.get() - before)
    }

    private val STATEMENT_METHODS = setOf("prepareStatement", "prepareCall", "createStatement")

    private class CountingConnection(private val target: Connection) : InvocationHandler {
        override fun invoke(proxy: Any, method: java.lang.reflect.Method, args: Array<out Any?>?): Any? {
            if (method.name in STATEMENT_METHODS) count.set(count.get() + 1)
            return try { method.invoke(target, *(args ?: emptyArray())) } catch (e: InvocationTargetException) { throw e.targetException }
        }
    }

    private fun counted(c: Connection): Connection =
        Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java), CountingConnection(c)) as Connection

    class CountingDataSource(target: DataSource) : DelegatingDataSource(target) {
        override fun getConnection(): Connection = counted(super.getConnection())
        override fun getConnection(username: String, password: String): Connection = counted(super.getConnection(username, password))
    }

    /** Imported by a test (`@Import(StatementCounter.Wrapper::class)`): a post-processor, so it wraps the DataSource as it is made. */
    class Wrapper : BeanPostProcessor {
        override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
            if (bean is DataSource && bean !is CountingDataSource) CountingDataSource(bean) else bean
    }
}
